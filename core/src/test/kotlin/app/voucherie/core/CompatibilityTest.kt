package app.voucherie.core

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Data written by released versions has to stay readable forever, on the phone and on the server.
 *
 * The folders in src/test/resources/compatibility were written by the version in their name. They must never be changed or
 * removed: they stand for the data that users have. If a version stores something in a new way, a folder is added with
 * `WRITE_COMPATIBILITY=1.5 ./gradlew :core:test --tests '*CompatibilityTest'`, run with and without MariaDB.
 */
class CompatibilityTest {
    @Serializable class StoredPhone(val deviceKey: String, val url: String?, val items: List<ItemRecord>, val values: Map<String, String>, val files: Map<String, String>)
    @Serializable class Expected(val coupons: Map<String, CouponData>, val images: Map<String, String?>, val documents: Map<String, String?>, val folders: List<String>, val groups: List<String>)

    private class FixedKey(val key: ByteArray) : DeviceKey {
        override fun wrap(plain: ByteArray) = Crypto.encrypt(key, plain, "device")
        override fun unwrap(wrapped: ByteArray) = Crypto.decrypt(key, wrapped, "device")
    }

    private val password = "correct horse battery"
    private val resetKey = "0123456789abcdef0123456789abcdef"
    private val folder = File("src/test/resources/compatibility")
    private val tables = "'users','sessions','vaults','members','items','images','documents','emails'"

    private suspend fun expected(repo: Repository): Expected {
        val coupons = repo.state.value.coupons
        return Expected(
            // The ids of files differ on phones that added the coupons to an account.
            coupons.associate { it.data.title to it.data.copy(imageId = it.data.imageId?.let { "" }, document = it.data.document?.copy(id = "")) },
            coupons.associate { it.data.title to repo.image(it.id)?.b64() }, coupons.associate { it.data.title to repo.document(it.id)?.b64() },
            repo.state.value.folders, repo.state.value.groups.map { it.name },
        )
    }

    private fun assertSame(message: String, expected: Expected, actual: Expected) {
        assertEquals(message, expected.coupons, actual.coupons)
        assertEquals(message, expected.images, actual.images)
        assertEquals(message, expected.documents, actual.documents)
        assertEquals(message, expected.groups, actual.groups)
    }

    private fun open(stored: StoredPhone, url: String): Repository {
        val key = FixedKey(stored.deviceKey.unb64())
        val store = MemoryStore()
        stored.items.forEach(store::putItem)
        stored.files.forEach { (id, data) -> store.files[id] = data.unb64() }
        store.values += stored.values
        // The server of this test has another address than back then.
        val account = key.unwrap(stored.values.getValue("account").unb64()).decodeToString()
        store.values["account"] = key.wrap((if (stored.url == null) account else account.replace(stored.url, url)).toByteArray()).b64()
        return Repository(store, key)
    }

    private inline fun <reified T> read(version: File, name: String): T = json.decodeFromString(File(version, name).readText())

    @Test
    fun `data of all released versions stays readable`() = runBlocking {
        val versions = folder.listFiles()!!.filter { it.isDirectory }
        assertTrue(versions.isNotEmpty())
        for (version in versions) {
            val offline = open(read(version, "offline-phone.json"), "").also { it.load() }
            val before = read<Expected>(version, "offline-expected.json")
            assertSame("$version", before, expected(offline))
            assertEquals(before.folders, offline.state.value.folders)

            val server = TestServer(resetKey) {
                database(
                    "foreach (explode(';', file_get_contents('${File(version, if (isMysql) "schema-mysql.sql" else "schema-sqlite.sql").absolutePath}')) as \$s) if (trim(\$s) !== '') \$p->exec(\$s);" +
                        "foreach (json_decode(file_get_contents('${File(version, "server.json").absolutePath}'), true) as \$t => \$rows) foreach (\$rows as \$r) {" +
                        "if (isset(\$r['last_used'])) \$r['last_used'] = time();" +
                        "\$p->prepare(\"INSERT INTO \$t (\" . implode(',', array_keys(\$r)) . ') VALUES (' . implode(',', array_fill(0, count(\$r), '?')) . ')')->execute(array_values(\$r)); }",
                )
            }
            try {
                // The phone goes on where it was, with changes that were not uploaded yet.
                val phone = open(read(version, "phone.json"), server.url).also { it.load() }
                val expected = read<Expected>(version, "expected.json")
                assertSame("$version", expected, expected(phone))
                assertTrue("${phone.state.value.syncError?.stackTraceToString()}", phone.sync())
                assertSame("$version after synchronising", expected, expected(phone))
                assertTrue(phone.state.value.coupons.none { it.pending })

                // A new phone with the old password, and with one that was reset
                val second = Repository(MemoryStore(), TestDeviceKey())
                second.signIn(server.url, "anna@example.com", password)
                assertTrue(second.sync())
                assertSame("$version on a second phone", expected, expected(second))
                second.requestReset(server.url, "anna@example.com")
                second.signOut()
                second.resetPassword(server.url, "anna@example.com", server.link("anna@example.com", "reset"), "another password")
                val third = Repository(MemoryStore(), TestDeviceKey())
                third.signIn(server.url, "anna@example.com", "another password")
                assertTrue(third.sync())
                assertSame("$version after resetting the password", expected, expected(third))
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun `write the data of this version`() = runBlocking {
        val version: String? = System.getenv("WRITE_COMPATIBILITY")
        assumeTrue(version != null)
        val target = File(folder, version!!).also { it.mkdirs() }
        val server = TestServer(resetKey)
        try {
            if (server.isMysql) {
                ApiClient(server.url).checkIsVoucherie()
                val sql = server.database("foreach ([$tables,'links','throttle','meta'] as \$t) echo \$p->query(\"SHOW CREATE TABLE \$t\")->fetch()[1], \";\\n\";")
                File(target, "schema-mysql.sql").writeText(sql)
                return@runBlocking
            }
            val picture = ByteArray(300) { (it * 31).toByte() }
            fun pdf() = NewDocument("Gutschein Zürich.pdf", "application/pdf", ByteArray(400) { (it * 7).toByte() })
            suspend fun fill(repo: Repository): String {
                val vault = repo.state.value.privateVaultId
                repo.save(null, vault, CouponData("Bäckerei", "Für Grossmami «50.–»", "12.50", "CHF", "2027-05-31", "7612345678900", "EAN_13", folder = "Essen"), picture)
                repo.save(null, vault, CouponData("With document", code = "ABC-123"), newDocument = pdf())
                repo.save(null, vault, CouponData("Percentage", amount = "20.00", currency = "%"))
                repo.createFolder("Empty folder")
                return repo.save(null, vault, CouponData("Only a title"))
            }
            suspend fun write(name: String, key: FixedKey, store: MemoryStore, repo: Repository, url: String?) {
                val stored = StoredPhone(key.key.b64(), url, store.items.values.toList(), store.values, store.files.mapValues { it.value.b64() })
                File(target, "${name}phone.json").writeText(json.encodeToString(StoredPhone.serializer(), stored))
                File(target, "${name}expected.json").writeText(json.encodeToString(Expected.serializer(), expected(repo)))
            }

            val offlineKey = FixedKey(Crypto.newKey())
            val offlineStore = MemoryStore()
            val offline = Repository(offlineStore, offlineKey).also { it.load(); fill(it) }
            write("offline-", offlineKey, offlineStore, offline, null)

            val key = FixedKey(Crypto.newKey())
            val store = MemoryStore()
            val anna = Repository(store, key).also { it.load() }
            val last = fill(anna)
            anna.register(server.url, "family-code", "anna@example.com", password)
            val ben = Repository(MemoryStore(), TestDeviceKey()).also { it.load() }
            ben.register(server.url, "family-code", "ben@example.com", password)
            ApiClient(server.url).call("confirmEmail") { put("token", JsonPrimitive(server.link("anna@example.com", "confirm"))) }
            anna.createGroup("Familie")
            val group = anna.state.value.groups.single().id
            anna.invite(group, anna.findUser(ContactCode.parse(ben.state.value.account!!.contactCode)!!))
            assertTrue(ben.sync())
            ben.acceptInvite(group)
            ben.save(null, group, CouponData("From Ben", amount = "80.00", currency = "EUR"), picture)
            assertTrue(ben.sync() && anna.sync())
            val rows = server.database(
                "\$a = []; foreach ([$tables] as \$t) \$a[\$t] = \$p->query(\"SELECT * FROM \$t\")->fetchAll(PDO::FETCH_ASSOC);" +
                    "\$a['meta'] = \$p->query('SELECT * FROM meta')->fetchAll(PDO::FETCH_ASSOC); echo json_encode(\$a);",
            )
            File(target, "server.json").writeText(rows)
            File(target, "schema-sqlite.sql").writeText(
                server.database("foreach (\$p->query(\"SELECT sql FROM sqlite_master WHERE type = 'table' AND name IN ($tables,'links','throttle','meta')\") as \$r) echo \$r[0], \";\\n\";"),
            )
            // Not uploaded yet
            anna.update(last) { it.copy(description = "Changed without a connection") }
            anna.save(null, group, CouponData("New without a connection", expires = "2028-02-29"), newDocument = pdf())
            write("", key, store, anna, server.url)
        } finally {
            server.stop()
        }
    }
}
