package app.voucherie.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

class MemoryStore : LocalStore {
    var items = mutableMapOf<String, ItemRecord>()
    var values = mutableMapOf<String, String>()
    val images = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    override fun loadItems() = items.values.toList()
    override fun putItem(item: ItemRecord) { items[item.id] = item }
    override fun removeItem(id: String) { items.remove(id) }
    override fun getValue(key: String) = values[key]
    override fun putValue(key: String, value: String?) { if (value == null) values.remove(key) else values[key] = value }
    override fun <T> transaction(block: () -> T): T {
        val before = items.toMutableMap() to values.toMutableMap()
        try {
            return block()
        } catch (e: Throwable) {
            items = before.first
            values = before.second
            throw e
        }
    }
    override fun readImage(imageId: String) = images[imageId]
    override fun writeImage(imageId: String, encrypted: ByteArray) { images[imageId] = encrypted }
    override fun deleteImage(imageId: String) { images.remove(imageId) }
    override fun imageIds() = images.keys.toSet()
}

class TestDeviceKey : DeviceKey {
    private val key = Crypto.newKey()
    override fun wrap(plain: ByteArray) = Crypto.encrypt(key, plain, "device")
    override fun unwrap(wrapped: ByteArray) = Crypto.decrypt(key, wrapped, "device")
}

/** One simulated phone. */
class Phone {
    val store = MemoryStore()
    val deviceKey = TestDeviceKey()
    var repo = Repository(store, deviceKey)
    val state get() = repo.state.value
    val titles get() = state.coupons.map { it.data.title }.toSet()
    fun coupon(title: String) = state.coupons.single { it.data.title == title }
    suspend fun restart() { repo = Repository(store, deviceKey).also { it.load() } }
    suspend fun syncOk() = assertTrue("${state.syncError?.stackTraceToString()}", repo.sync())
}

/** Runs the app's real sync code against the real PHP server. */
class RepositoryTest {
    private lateinit var server: Process
    private lateinit var url: String
    private val dir: File = Files.createTempDirectory("voucherie-test").toFile()
    private val phones = mutableListOf<Phone>()
    private val picture = ByteArray(50_000) { (it * 31).toByte() }
    private val password = "correct horse battery"

    @Before
    fun startServer() {
        val port = ServerSocket(0).use { it.localPort }
        url = "http://127.0.0.1:$port"
        // Set VOUCHERIE_TEST_DSN (plus _USER and _PASSWORD) to run against MySQL/MariaDB. Its tables are dropped first!
        val mysql = System.getenv("VOUCHERIE_TEST_DSN")
        val config = File(dir, "config.php")
        config.writeText(
            """<?php return ['db_dsn' => '${mysql ?: "sqlite:$dir/db.sqlite"}', 'db_user' => '${System.getenv("VOUCHERIE_TEST_USER").orEmpty()}',
                'db_password' => '${System.getenv("VOUCHERIE_TEST_PASSWORD").orEmpty()}',
                'registration_code' => 'family-code', 'allow_insecure_http' => true];""",
        )
        if (mysql != null) {
            val reset = File(dir, "reset.php")
            reset.writeText(
                "<?php \$c = require '$config'; \$p = new PDO(\$c['db_dsn'], \$c['db_user'], \$c['db_password']);" +
                    "foreach (['images','items','members','vaults','sessions','users','throttle','meta'] as \$t) \$p->exec(\"DROP TABLE IF EXISTS \$t\");",
            )
            check(ProcessBuilder("php", reset.path).inheritIO().start().waitFor() == 0)
        }
        server = ProcessBuilder("php", "-S", "127.0.0.1:$port", "-t", System.getenv("VOUCHERIE_SERVER_DIR"))
            .apply { environment() += mapOf("VOUCHERIE_CONFIG" to config.path, "PHP_CLI_SERVER_WORKERS" to "4") }
            .redirectErrorStream(true).redirectOutput(File(dir, "server.log")).start()
        repeat(100) {
            runCatching { Socket("127.0.0.1", port).close() }.onSuccess { return }
            Thread.sleep(50)
        }
        error("PHP server did not start")
    }

    @After
    fun stopServer() {
        server.toHandle().descendants().forEach { it.destroy() }
        server.destroy()
        val log = File(dir, "server.log").readText()
        dir.deleteRecursively()
        assertFalse(log, "voucherie:" in log || "Warning" in log)
    }

    private fun phone() = runBlocking { Phone().also { it.repo.load(); phones += it } }
    private suspend fun Phone.register(name: String) = repo.register(url, "family-code", name, password)
    private suspend fun Phone.add(title: String, vault: String = state.privateVaultId, image: ByteArray? = null, amount: String? = null) =
        repo.save(null, vault, CouponData(title, amount = amount), image)

    /** Anna and Ben with a common group. */
    private suspend fun family(): Triple<Phone, Phone, String> {
        val anna = phone().also { it.register("anna") }
        val ben = phone().also { it.register("ben") }
        anna.repo.createGroup("Family")
        val group = anna.state.groups.single().id
        val code = ContactCode.parse(ben.state.account!!.contactCode)!!
        anna.repo.invite(group, anna.repo.findUser(code))
        ben.syncOk()
        ben.repo.acceptInvite(group)
        return Triple(anna, ben, group)
    }

    @Test
    fun `works offline without account and survives a restart`() = runBlocking {
        val phone = phone()
        val id = phone.add("Bakery", image = picture)
        phone.repo.createFolder("Food")
        phone.repo.update(id) { it.copy(folder = "Food", amount = "5.00") }
        assertFalse(phone.repo.sync())
        phone.restart()
        assertEquals("5.00", phone.coupon("Bakery").data.amount)
        assertArrayEquals(picture, phone.repo.image(id))
        phone.repo.renameFolder("food", "Treats")
        assertEquals(listOf("Treats"), phone.state.folders)
        assertEquals("Treats", phone.coupon("Bakery").data.folder)
        phone.repo.delete(id)
        assertTrue(phone.store.items.isEmpty() && phone.store.images.isEmpty())
    }

    @Test
    fun `nothing readable is stored on phone or server`() = runBlocking {
        val phone = phone()
        phone.register("anna")
        phone.repo.createGroup("SecretGroup")
        phone.repo.createFolder("SecretFolder")
        phone.repo.save(null, phone.state.privateVaultId, CouponData("SecretTitle", code = "SecretCode"), picture)
        phone.syncOk()
        val local = phone.store.items.toString() + phone.store.values
        assertFalse("Secret" in local)
        assertFalse(phone.state.account!!.username in phone.store.values.getValue("account"))
        if (System.getenv("VOUCHERIE_TEST_DSN") == null) {
            val disk = dir.listFiles()!!.filter { it.name.startsWith("db.sqlite") }.joinToString("") { it.readText(Charsets.ISO_8859_1) }
            assertTrue("anna" in disk) // proves that we are looking at the right file
            assertFalse("Secret" in disk || password in disk || picture.b64().take(100) in disk)
        }
    }

    @Test
    fun `coupons reach a second phone, including those entered before registering`() = runBlocking {
        val first = phone()
        val id = first.add("Early", image = picture)
        first.register("anna")
        first.syncOk()
        assertFalse(first.coupon("Early").pending)

        val second = phone()
        second.add("Typed on second phone", image = picture)
        second.repo.signIn(url, " Anna ", password)
        second.syncOk()
        assertEquals(setOf("Early", "Typed on second phone"), second.titles)
        server.toHandle().descendants().forEach { it.destroy() }
        server.destroy().also { server.waitFor() }
        assertArrayEquals("image must be available offline", picture, second.repo.image(id))
        assertArrayEquals(picture, second.repo.image(second.coupon("Typed on second phone").id))
        assertFalse(second.repo.sync())
        assertNotNull(second.state.syncError)
        assertEquals(2, second.titles.size)
    }

    @Test
    fun `sharing a coupon with a group`() = runBlocking {
        val (anna, ben, group) = family()
        assertEquals("Family", ben.state.groups.single().name)
        assertEquals(setOf("anna", "ben"), ben.state.groups.single().members.map { it.username }.toSet())
        anna.add("Private")
        val id = anna.add("Shared", image = picture, amount = "50.00")
        anna.syncOk()
        ben.syncOk()
        assertEquals("only shared coupons may be visible", emptySet<String>(), ben.titles)

        // Moving gives the coupon a new identity, encrypted with the group's key.
        val moved = anna.repo.save(id, group, anna.coupon("Shared").data)
        assertEquals(setOf("Private", "Shared"), anna.titles)
        anna.syncOk()
        ben.syncOk()
        assertEquals(setOf("Shared"), ben.titles)
        assertArrayEquals(picture, ben.repo.image(moved))

        ben.repo.update(moved) { it.copy(amount = "20.00") }
        ben.syncOk()
        anna.syncOk()
        assertEquals("20.00", anna.coupon("Shared").data.amount)
        assertEquals("ben", anna.coupon("Shared").updatedBy)

        // Moving it back takes it away from Ben.
        anna.repo.save(moved, anna.state.privateVaultId, anna.coupon("Shared").data)
        anna.syncOk()
        ben.syncOk()
        assertTrue(ben.titles.isEmpty() && ben.store.images.isEmpty())
        assertArrayEquals(picture, anna.repo.image(anna.coupon("Shared").id))
    }

    @Test
    fun `concurrent edits are merged and a redeemed coupon stays gone`() = runBlocking {
        val (anna, ben, group) = family()
        val id = anna.add("Voucher", group, amount = "100.00")
        val other = anna.add("Once", group)
        anna.syncOk()
        ben.syncOk()

        anna.repo.update(id) { it.copy(amount = "70.00", description = "from grandma") }
        ben.repo.update(id) { it.copy(amount = "60.00") }
        anna.repo.delete(other)
        ben.repo.update(other) { it.copy(title = "Once (edited)") }
        anna.syncOk()
        ben.syncOk()
        anna.syncOk()
        for (phone in listOf(anna, ben)) {
            assertEquals(setOf("Voucher"), phone.titles)
            assertEquals("60.00", phone.coupon("Voucher").data.amount)
            assertEquals("from grandma", phone.coupon("Voucher").data.description)
        }
        assertTrue(ben.coupon("Voucher").needsReview)
        ben.repo.markReviewed(id)
        assertFalse(ben.coupon("Voucher").needsReview)
    }

    @Test
    fun `simultaneous syncing loses nothing`() = runBlocking {
        val (anna, ben, group) = family()
        val id = anna.add("Counter", group)
        anna.syncOk()
        ben.syncOk()
        listOf(anna to "a", ben to "b").map { (phone, name) ->
            async {
                repeat(8) {
                    phone.add("$name$it", group)
                    if (name == "a") phone.repo.update(id) { d -> d.copy(description = "$it") } else phone.repo.update(id) { d -> d.copy(folder = "$it") }
                    phone.syncOk()
                }
            }
        }.awaitAll()
        repeat(2) { anna.syncOk(); ben.syncOk() }
        assertEquals(17, anna.titles.size)
        assertEquals(anna.titles, ben.titles)
        assertEquals("7" to "7", anna.coupon("Counter").data.run { description to folder })
        assertEquals(anna.coupon("Counter").data, ben.coupon("Counter").data)
    }

    @Test
    fun `leaving or being removed ends access, unsent coupons are kept`() = runBlocking {
        val (anna, ben, group) = family()
        anna.add("Shared", group)
        anna.syncOk()
        ben.syncOk()
        val own = ben.add("Ben's", image = picture)
        ben.syncOk()
        ben.repo.save(own, group, ben.coupon("Ben's").data) // offline: not uploaded yet
        val benId = anna.state.groups.single().members.single { it.username == "ben" }.userId
        anna.repo.removeMember(group, benId)
        ben.syncOk()
        ben.syncOk()
        assertTrue(ben.state.groups.isEmpty())
        assertEquals(setOf("Ben's"), ben.titles)
        assertArrayEquals(picture, ben.repo.image(ben.coupon("Ben's").id))
        anna.syncOk()
        assertEquals(setOf("Shared"), anna.titles)

        // A group with coupons cannot be deleted by accident.
        assertEquals("group_not_empty", code { anna.repo.deleteGroup(group) })
        anna.repo.delete(anna.coupon("Shared").id)
        anna.syncOk()
        anna.repo.deleteGroup(group)
        assertTrue(anna.state.groups.isEmpty())
    }

    @Test
    fun `passwords can be changed and reset, which signs out other phones`() = runBlocking {
        val anna = phone()
        val lostCode = anna.register("anna")
        val recovery = anna.repo.changeRecoveryCode(password)
        anna.add("Kept")
        anna.syncOk()
        val tablet = phone()
        tablet.repo.signIn(url, "anna", password)

        assertEquals("wrong_credentials", code { anna.repo.changePassword("wrong password", "new password 1") })
        anna.repo.changePassword(password, "new password 1")
        anna.syncOk()
        tablet.add("Offline on tablet")
        assertFalse(tablet.repo.sync())
        assertTrue(tablet.state.account!!.signedOut)
        assertEquals("wrong_credentials", code { tablet.repo.signIn(url, "anna", password) })
        tablet.repo.signIn(url, "anna", "new password 1")
        tablet.syncOk()
        assertEquals(setOf("Kept", "Offline on tablet"), tablet.titles)

        val new = phone()
        assertEquals("wrong_credentials", code { new.repo.resetPassword(url, "anna", RecoveryCode.generate(), "new password 2") })
        assertEquals("wrong_credentials", code { new.repo.resetPassword(url, "anna", lostCode, "new password 2") })
        new.repo.resetPassword(url, "anna", recovery, "new password 2")
        new.repo.signIn(url, "anna", "new password 2")
        new.syncOk()
        assertEquals(tablet.titles, new.titles)

        assertEquals("wrong_credentials", code { new.repo.deleteAccount("nope nope nope") })
        new.repo.deleteAccount("new password 2")
        assertNull(new.state.account)
        assertTrue(new.titles.isEmpty())
        assertEquals("wrong_credentials", code { phone().repo.signIn(url, "anna", "new password 2") })
    }

    @Test
    fun `strangers are kept out`() = runBlocking {
        assertEquals("bad_registration_code", code { phone().repo.register(url, "guess", "eve", password) })
        val (anna, _, group) = family()
        assertEquals("username_taken", code { phone().register("anna") })
        val eve = phone().also { it.register("eve") }
        val coupon = anna.add("Shared", group, picture)
        anna.syncOk()
        val token = json.decodeFromString(Account.serializer(), eve.deviceKey.unwrap(eve.store.values.getValue("account").unb64()).decodeToString()).token
        val api = ApiClient(url, token)
        val imageId = anna.coupon("Shared").data.imageId!!
        fun attack(action: String, vararg fields: Pair<String, Any>) = runCatching {
            api.call(action) {
                fields.forEach { (k, v) -> if (v is Int) put(k, kotlinx.serialization.json.JsonPrimitive(v)) else put(k, kotlinx.serialization.json.JsonPrimitive(v.toString())) }
            }
        }.exceptionOrNull().let { (it as ApiException).code }
        assertEquals("not_found", attack("getImage", "id" to coupon, "imageId" to imageId))
        assertEquals("forbidden", attack("deleteItem", "id" to coupon, "vaultId" to group))
        assertEquals("forbidden", attack("deleteItem", "id" to coupon, "vaultId" to group))
        assertEquals("forbidden", attack("putItem", "id" to coupon, "vaultId" to group, "rev" to 2, "blob" to "AAAA"))
        assertEquals("forbidden", attack("putItem", "id" to coupon, "vaultId" to eve.state.privateVaultId, "rev" to 2, "blob" to "AAAA"))
        assertEquals("forbidden", attack("renameGroup", "id" to group, "nameBlob" to "AAAA"))
        assertEquals("forbidden", attack("deleteGroup", "id" to group))
        assertEquals("forbidden", attack("invite", "vaultId" to group, "userId" to 3, "sealedKey" to "AAAA"))
        assertEquals("not_found", attack("acceptInvite", "vaultId" to group, "wrappedKey" to "AAAA"))
        assertEquals("forbidden", attack("removeMember", "vaultId" to group, "userId" to 2))
        assertEquals("unknown_action", attack("authenticate"))
        assertEquals("signed_out", code { ApiClient(url, "x").call("sync") })
        assertEquals("signed_out", code { ApiClient(url).call("sync") })
        eve.syncOk()
        assertTrue(eve.titles.isEmpty())
        anna.syncOk()
        assertArrayEquals(picture, anna.repo.image(coupon))
    }

    @Test
    fun `guessing passwords gets blocked`() = runBlocking {
        phone().register("anna")
        val api = ApiClient(url)
        val codes = (1..12).map {
            code { api.call("login") { put("username", kotlinx.serialization.json.JsonPrimitive("anna")); put("authKey", kotlinx.serialization.json.JsonPrimitive(Crypto.newKey().b64())) } }
        }
        assertEquals("wrong_credentials", codes[0])
        assertEquals("too_many_attempts", codes[11])
        assertEquals("too_many_attempts", code { phone().repo.signIn(url, "anna", password) })
    }

    @Test
    fun `a contact with a swapped key is refused`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        phone().register("ben")
        assertThrows(KeyMismatch::class.java) { runBlocking { anna.repo.findUser(ContactCode("ben", Crypto.newKey())) } }
        assertFalse(anna.repo.findUser("ben").verified)
        assertEquals("no_such_user", code { anna.repo.findUser("nobody") })
        assertNull(ContactCode.parse("https://example.com"))
    }

    @Test
    fun `only https servers are accepted`() {
        assertEquals("https://example.com/v", ApiClient.normalizeUrl(" example.com/v/index.php "))
        for (bad in listOf("http://example.com", "ftp://example.com", "", "https://", "https://user@example.com", "http://127.0.0.1.evil.com")) {
            assertThrows(bad, InvalidServerAddress::class.java) { ApiClient.normalizeUrl(bad) }
        }
    }

    private suspend fun code(block: suspend () -> Unit): String? = try {
        block()
        null
    } catch (e: IOException) {
        (e as? ApiException)?.code ?: e.toString()
    }
}
