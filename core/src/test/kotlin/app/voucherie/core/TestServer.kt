package app.voucherie.core

import org.junit.Assert.assertTrue
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/**
 * The real PHP server with an empty database.
 * @param prepare may fill the database before the first request
 */
class TestServer(resetKey: String = Crypto.newKey().b64(), prepare: TestServer.() -> Unit = {}) {
    val dir: File = Files.createTempDirectory("voucherie-test").toFile()
    private val port = ServerSocket(0).use { it.localPort }
    val url = "http://127.0.0.1:$port"
    val mails = File(dir, "mails")
    /** Problems in the server's log make the test fail, except for this one. */
    var mayLog: String? = null

    // Set VOUCHERIE_TEST_DSN (plus _USER and _PASSWORD) to run against MySQL/MariaDB. Its tables are dropped first!
    private val mysqlDsn: String? = System.getenv("VOUCHERIE_TEST_DSN")
    val isMysql = mysqlDsn != null
    private val config = File(dir, "config.php")
    private val process: Process

    init {
        // Instead of being sent, mails are put into a folder.
        mails.mkdirs()
        File(dir, "sendmail").writeText("cat > $dir/mail.\$\$ && mv $dir/mail.\$\$ $mails/\$(date +%s%N)")
        config.writeText(
            """<?php return ['db_dsn' => '${mysqlDsn ?: "sqlite:$dir/db.sqlite"}', 'db_user' => '${System.getenv("VOUCHERIE_TEST_USER").orEmpty()}',
                'db_password' => '${System.getenv("VOUCHERIE_TEST_PASSWORD").orEmpty()}',
                'url' => '$url', 'mail_from' => 'voucherie@example.com', 'reset_key' => '$resetKey',
                'registration_code' => 'family-code', 'allow_insecure_http' => true];""",
        )
        if (isMysql) {
            database("foreach (['links','emails','documents','images','items','members','vaults','sessions','users','throttle','meta'] as \$t) \$p->exec(\"DROP TABLE IF EXISTS \$t\");")
        }
        prepare()
        process = ProcessBuilder("php", "-d", "sendmail_path=sh $dir/sendmail", "-S", "127.0.0.1:$port", "-t", System.getenv("VOUCHERIE_SERVER_DIR"))
            .apply { environment() += mapOf("VOUCHERIE_CONFIG" to config.path, "PHP_CLI_SERVER_WORKERS" to "4") }
            .redirectErrorStream(true).redirectOutput(File(dir, "server.log")).start()
        check((1..100).any { Thread.sleep(50); runCatching { Socket("127.0.0.1", port).close() }.isSuccess }) { "PHP server did not start" }
    }

    fun kill() {
        process.toHandle().descendants().forEach { it.destroy() }
        process.destroy()
        process.waitFor()
    }

    fun stop() {
        kill()
        val log = File(dir, "server.log").readText()
        dir.deleteRecursively()
        val problems = log.lines().filter { ("voucherie:" in it || "Warning" in it) && (mayLog == null || mayLog!! !in it) }
        assertTrue(log, problems.isEmpty())
    }

    /** Runs PHP code with \$p as the connection to the database, and returns what it prints. */
    fun database(code: String): String {
        val script = File(dir, "db.php")
        script.writeText("<?php const VOUCHERIE = 1; \$c = require '$config'; \$p = new PDO(\$c['db_dsn'], \$c['db_user'], \$c['db_password'], [PDO::ATTR_ERRMODE => PDO::ERRMODE_EXCEPTION]); $code")
        val process = ProcessBuilder("php", script.path).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        val output = process.inputStream.readBytes().decodeToString()
        check(process.waitFor() == 0) { output }
        return output
    }

    /** The secret from the link in the newest mail to [email]. */
    fun link(email: String, page: String, count: Int = 1): String {
        repeat(100) {
            val found = mails.listFiles()!!.sortedBy { it.name }.map { it.readText() }.filter { "To: $email" in it && "page=$page#" in it }
            if (found.size >= count) return Regex(Regex.escape("$url/index.php?page=$page#") + "([a-f0-9]{64})").find(found.last())!!.groupValues[1]
            Thread.sleep(50)
        }
        error("No mail: " + mails.listFiles()!!.map { it.readText() })
    }
}
