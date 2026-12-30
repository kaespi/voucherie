package app.voucherie.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class MemoryStore : LocalStore {
    var items = mutableMapOf<String, ItemRecord>()
    var values = mutableMapOf<String, String>()
    val files = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    override fun loadItems() = items.values.toList()
    var failOnItem = false
    override fun putItem(item: ItemRecord) { if (failOnItem) throw IOException("Full") else items[item.id] = item }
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
    override fun readFile(fileId: String) = files[fileId]
    override fun writeFile(fileId: String, encrypted: ByteArray) { files[fileId] = encrypted }
    override fun deleteFile(fileId: String) { files.remove(fileId) }
    override fun fileIds() = files.keys.toSet()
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
    private val server = TestServer()
    private val url get() = server.url
    private val phones = mutableListOf<Phone>()
    private val picture = ByteArray(50_000) { (it * 31).toByte() }
    private val password = "correct horse battery"

    @After
    fun stopServer() = server.stop()

    private fun account(phone: Phone) =
        json.decodeFromString(Account.serializer(), phone.deviceKey.unwrap(phone.store.values.getValue("account").unb64()).decodeToString())

    private fun phone() = runBlocking { Phone().also { it.repo.load(); phones += it } }
    private suspend fun Phone.register(name: String) = repo.register(url, "family-code", "$name@example.com", password)

    private fun link(email: String, page: String, count: Int = 1) = server.link(email, page, count)
    private fun confirm(token: String) = ApiClient(url).call("confirmEmail") { put("token", JsonPrimitive(token)) }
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
        assertTrue(phone.store.items.isEmpty() && phone.store.files.isEmpty())
    }

    @Test
    fun `nothing readable is stored on phone or server`() = runBlocking {
        val phone = phone()
        phone.register("anna")
        phone.repo.createGroup("SecretGroup")
        phone.repo.createFolder("SecretFolder")
        phone.repo.save(null, phone.state.privateVaultId, CouponData("SecretTitle", code = "SecretCode"), picture, NewDocument("Secret.txt", "text/plain", "SecretText".toByteArray()))
        phone.syncOk()
        val local = phone.store.items.toString() + phone.store.values
        assertFalse("Secret" in local || phone.store.files.values.any { "Secret" in it.decodeToString() })
        assertFalse(phone.state.account!!.username in phone.store.values.getValue("account"))
        if (System.getenv("VOUCHERIE_TEST_DSN") == null) {
            val disk = server.dir.listFiles()!!.filter { it.name.startsWith("db.sqlite") }.joinToString("") { it.readText(Charsets.ISO_8859_1) }
            assertTrue("anna@example.com" in disk) // proves that we are looking at the right file
            assertFalse("Secret" in disk || password in disk || picture.b64().take(100) in disk)
            // The spare key for resetting the password is of no use without config.php.
            val key = account(phone).accountKey
            assertFalse(key in disk || key.unb64().toString(Charsets.ISO_8859_1) in disk)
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
        second.repo.save(null, second.state.privateVaultId, CouponData("Typed on second phone"), picture, pdf())
        second.repo.signIn(url, " Anna@Example.com ", password)
        second.syncOk()
        assertEquals(setOf("Early", "Typed on second phone"), second.titles)
        server.kill()
        assertArrayEquals("image must be available offline", picture, second.repo.image(id))
        assertArrayEquals(picture, second.repo.image(second.coupon("Typed on second phone").id))
        assertArrayEquals(pdf().bytes, second.repo.document(second.coupon("Typed on second phone").id))
        assertFalse(second.repo.sync())
        assertNotNull(second.state.syncError)
        assertEquals(2, second.titles.size)
    }

    @Test
    fun `sharing a coupon with a group`() = runBlocking {
        val (anna, ben, group) = family()
        assertEquals("Family", ben.state.groups.single().name)
        assertEquals(setOf("anna@example.com", "ben@example.com"), ben.state.groups.single().members.map { it.username }.toSet())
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
        assertEquals("ben@example.com", anna.coupon("Shared").updatedBy)

        // Moving it back takes it away from Ben.
        anna.repo.save(moved, anna.state.privateVaultId, anna.coupon("Shared").data)
        anna.syncOk()
        ben.syncOk()
        assertTrue(ben.titles.isEmpty() && ben.store.files.isEmpty())
        assertArrayEquals(picture, anna.repo.image(anna.coupon("Shared").id))
    }

    private fun database(code: String) { server.database(code) }
    private fun pdf(size: Int = 1000) = NewDocument("Gutschein.pdf", "application/pdf", ByteArray(size) { (it * 7).toByte() })

    @Test
    fun `a document stays with its coupon`() = runBlocking {
        val (anna, ben, group) = family()
        val large = pdf(MAX_DOCUMENT_BYTES)
        val id = anna.repo.save(null, anna.state.privateVaultId, CouponData("Hotel"), picture, large)
        assertEquals(Document(anna.coupon("Hotel").data.document!!.id, "Gutschein.pdf", "application/pdf", MAX_DOCUMENT_BYTES), anna.coupon("Hotel").data.document)
        assertEquals(1, anna.state.coupons.query(ListQuery("gutschein")).size)
        anna.syncOk()

        // Sharing encrypts it anew; editing other things keeps it.
        val shared = anna.repo.save(id, group, anna.coupon("Hotel").data)
        anna.repo.update(shared) { it.copy(description = "Two nights") }
        anna.syncOk()
        ben.syncOk()
        assertEquals(2, ben.store.files.size)
        assertArrayEquals(large.bytes, ben.repo.document(shared))
        assertArrayEquals(picture, ben.repo.image(shared))

        // Ben replaces it, then Anna removes it.
        ben.repo.save(shared, group, ben.coupon("Hotel").data, newDocument = NewDocument("new.txt", "text/plain", "hello".toByteArray()))
        ben.syncOk()
        anna.syncOk()
        assertEquals("new.txt", anna.coupon("Hotel").data.document?.name)
        assertEquals("hello", anna.repo.document(shared)?.decodeToString())
        anna.repo.save(shared, group, anna.coupon("Hotel").data.copy(document = null))
        anna.syncOk()
        ben.syncOk()
        for (phone in listOf(anna, ben)) {
            assertNull(phone.coupon("Hotel").data.document)
            assertNull(phone.repo.document(shared))
            assertEquals(1, phone.store.files.size)
        }
        database("if (\$p->query('SELECT COUNT(*) FROM documents')->fetchColumn() != 0) exit(1);")
        assertThrows(IllegalArgumentException::class.java) { pdf(MAX_DOCUMENT_BYTES + 1) }
        Unit
    }

    @Test
    fun `two people attaching documents at the same time`() = runBlocking {
        val (anna, ben, group) = family()
        val id = anna.add("Voucher", group)
        anna.syncOk()
        ben.syncOk()
        repeat(5) { round ->
            listOf(anna to "a$round", ben to "b$round").map { (phone, name) ->
                async {
                    phone.repo.save(id, group, phone.coupon("Voucher").data, newDocument = NewDocument(name, "text/plain", name.toByteArray()))
                    phone.syncOk()
                }
            }.awaitAll()
            repeat(2) { anna.syncOk(); ben.syncOk() }
            assertEquals(anna.coupon("Voucher").data, ben.coupon("Voucher").data)
            for (phone in listOf(anna, ben)) assertEquals(phone.coupon("Voucher").data.document!!.name, phone.repo.document(id)?.decodeToString())
        }
        // Deleting a coupon, even one that never arrived, leaves nothing behind.
        anna.repo.delete(id)
        anna.syncOk()
        database("if (\$p->query('SELECT COUNT(*) FROM documents')->fetchColumn() != 0) exit(1);")
    }

    @Test
    fun `a server of version 1 is upgraded and phones of version 1 cannot lose documents`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        val vault = anna.state.privateVaultId
        val id = anna.add("Old", image = picture)
        anna.syncOk()
        database(
            "\$p->exec('DROP TABLE links'); \$p->exec('DROP TABLE emails'); \$p->exec('DROP TABLE documents'); \$p->exec('ALTER TABLE items DROP COLUMN document_id'); \$p->exec(\"UPDATE meta SET v = '1' WHERE k = 'schema'\");",
        )
        // Several first requests at once
        (1..4).map { async(kotlinx.coroutines.Dispatchers.IO) { assertEquals("signed_out", code { ApiClient(url).call("sync") }) } }.awaitAll()
        anna.repo.save(id, vault, anna.coupon("Old").data, newDocument = pdf())
        anna.syncOk()
        val second = phone()
        second.repo.signIn(url, "anna@example.com", password)
        second.syncOk()
        assertArrayEquals(pdf().bytes, second.repo.document(id))
        assertArrayEquals(picture, second.repo.image(id))

        // Accounts from before version 1.3 have no address yet.
        assertEquals(EmailStatus(), second.state.account!!.email)
        second.repo.setEmail("mail@example.com", password)
        assertEquals(EmailStatus(pending = "mail@example.com"), second.state.account!!.email)
        confirm(link("mail@example.com", "confirm"))
        second.syncOk()
        assertEquals(EmailStatus("mail@example.com"), second.state.account!!.email)
        phone().repo.signIn(url, "Mail@example.com", password)

        // What version 1 would send
        val account = account(anna)
        assertEquals("update_app", code {
            ApiClient(url, account.token).call("putItem") {
                put("vaultId", JsonPrimitive(vault)); put("id", JsonPrimitive(id)); put("rev", JsonPrimitive(3)); put("blob", JsonPrimitive("AAAA"))
            }
        })
        // An edit made with version 1 that is still waiting when the app is updated
        val vaults = json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(VaultRecord.serializer()), anna.store.values.getValue("vaults"))
        val key = Crypto.decrypt(account.accountKey.unb64(), vaults.single().wrappedKey.unb64(), "vault-key|$vault")
        val imageId = anna.coupon("Old").data.imageId
        val draft = Crypto.encrypt(key, """{"title":"Edited","imageId":"$imageId"}""".toByteArray(), "draft|$vault|$id").b64()
        anna.store.putItem(anna.store.items.getValue(id).copy(draft = draft))
        anna.restart()
        assertEquals("Gutschein.pdf", anna.coupon("Edited").data.document?.name)
        anna.syncOk()
        second.syncOk()
        assertArrayEquals(pdf().bytes, second.repo.document(second.coupon("Edited").id))
    }

    /** Uploads [text] as the contents of a coupon, like a future version of the app might. */
    private fun putFromNewerApp(phone: Phone, id: String, rev: Int, text: String) {
        val account = account(phone)
        val vault = account.privateVaultId
        val wrapped = json.decodeFromString<List<VaultRecord>>(phone.store.values.getValue("vaults")).single { it.id == vault }.wrappedKey
        val key = Crypto.decrypt(account.accountKey.unb64(), wrapped.unb64(), "vault-key|$vault")
        ApiClient(url, account.token).call("putItem") {
            put("vaultId", JsonPrimitive(vault)); put("id", JsonPrimitive(id)); put("rev", JsonPrimitive(rev))
            put("blob", JsonPrimitive(Crypto.encrypt(key, text.toByteArray(), "item|$vault|$id|$rev").b64())); put("documentId", JsonNull)
        }
    }

    @Test
    fun `what a newer app has added is kept when an older one edits the coupon`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        val id = Crypto.newId()
        putFromNewerApp(anna, id, 1, """{"title":"Bakery","amount":"10.00","cardNumber":"4711","places":["Bern","Basel"]}""")
        anna.syncOk()
        anna.repo.update(id) { it.copy(amount = "5.00") }
        anna.restart()
        anna.syncOk()
        val second = phone().also { it.repo.signIn(url, "anna@example.com", password) }
        val data = second.coupon("Bakery").data
        assertEquals("5.00", data.amount)
        assertEquals(json.parseToJsonElement("""{"cardNumber":"4711","places":["Bern","Basel"]}"""), JsonObject(data.unknown))
    }

    @Test
    fun `coupons that only a newer app understands are kept`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        val known = anna.add("Known", image = picture, amount = "10.00")
        anna.syncOk()
        val id = Crypto.newId()
        val future = """{"title":{"de":"Bäckerei"}}"""
        putFromNewerApp(anna, id, 1, future)
        putFromNewerApp(anna, known, 2, future)
        repeat(2) {
            anna.syncOk()
            assertEquals(1, anna.state.unreadable)
            assertEquals("the last version that could be read stays", setOf("Known"), anna.titles)
            assertArrayEquals(picture, anna.repo.image(known))
            anna.restart()
        }
        assertEquals(setOf(known, id), anna.store.items.keys)
        // Nothing is cleaned up as long as it is unknown what belongs to the unreadable coupon.
        anna.store.writeFile("future-file", picture)
        anna.repo.delete(anna.add("Other", image = picture))
        assertTrue("future-file" in anna.store.fileIds())

        // As soon as they can be read, they are there, although nothing else has changed.
        putFromNewerApp(anna, id, 2, """{"title":"Bäckerei"}""")
        putFromNewerApp(anna, known, 3, """{"title":"Known","amount":"7.00"}""")
        anna.syncOk()
        assertEquals(0, anna.state.unreadable)
        assertEquals(setOf("Known", "Bäckerei"), anna.titles)
        assertEquals("7.00", anna.coupon("Known").data.amount)
    }

    @Test
    fun `coupons on the phone are never given up by themselves`() = runBlocking {
        val phone = phone()
        val id = phone.add("Bakery", image = picture)
        val item = phone.store.items.getValue(id)

        // A version that cannot read it does not erase it by signing in.
        phone.store.items[id] = item.copy(draft = "AAAA")
        phone.restart()
        assertEquals(1, phone.state.unreadable)
        val other = phone().also { it.register("anna") }
        assertThrows(UnreadableCoupons::class.java) { runBlocking { phone.repo.signIn(url, "anna@example.com", password) } }
        assertEquals(1, phone.store.files.size)
        phone.store.items[id] = item
        phone.restart()
        assertArrayEquals(picture, phone.repo.image(phone.coupon("Bakery").id))

        val image = phone.coupon("Bakery").data.imageId!!
        val file = phone.store.files.put(image, ByteArray(100))!!
        assertThrows(UnreadableCoupons::class.java) { runBlocking { phone.repo.signIn(url, "anna@example.com", password) } }
        phone.store.files[image] = file

        // If signing in fails half-way, for example because the storage is full, nothing is gone.
        phone.store.failOnItem = true
        assertThrows(IOException::class.java) { runBlocking { phone.repo.signIn(url, "anna@example.com", password) } }
        phone.store.failOnItem = false
        assertArrayEquals(picture, phone.repo.image(phone.coupon("Bakery").id))

        // Without its key, a phone does not start over either.
        val account = phone.store.values.remove("account")!!
        assertThrows(java.security.GeneralSecurityException::class.java) { runBlocking { phone.restart() } }
        phone.store.values["account"] = account
        phone.restart()
        assertEquals(setOf("Bakery"), phone.titles)
        assertEquals(emptySet<String>(), other.titles)
    }

    @Test
    fun `older server files do not touch a newer database`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        database("\$p->exec(\"UPDATE meta SET v = '999' WHERE k = 'schema'\");")
        anna.add("Bakery")
        assertFalse(anna.repo.sync())
        assertEquals("database_newer", (anna.state.syncError as ApiException).code)
        database("if (\$p->query(\"SELECT v FROM meta WHERE k = 'schema'\")->fetchColumn() !== '999') exit(1); \$p->exec(\"UPDATE meta SET v = '3' WHERE k = 'schema'\");")
        anna.syncOk()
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
        ben.repo.save(own, group, ben.coupon("Ben's").data, newDocument = pdf()) // offline: not uploaded yet
        val benId = anna.state.groups.single().members.single { it.username == "ben@example.com" }.userId
        anna.repo.removeMember(group, benId)
        ben.syncOk()
        ben.syncOk()
        assertTrue(ben.state.groups.isEmpty())
        assertEquals(setOf("Ben's"), ben.titles)
        assertArrayEquals(picture, ben.repo.image(ben.coupon("Ben's").id))
        assertArrayEquals(pdf().bytes, ben.repo.document(ben.coupon("Ben's").id))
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
    fun `passwords can be changed, which signs out other phones`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        anna.add("Kept")
        anna.syncOk()
        val tablet = phone()
        tablet.repo.signIn(url, "anna@example.com", password)

        assertEquals("wrong_credentials", code { anna.repo.changePassword("wrong password", "new password 1") })
        anna.repo.changePassword(password, "new password 1")
        anna.syncOk()
        tablet.add("Offline on tablet")
        assertFalse(tablet.repo.sync())
        assertTrue(tablet.state.account!!.signedOut)
        assertEquals("wrong_credentials", code { tablet.repo.signIn(url, "anna@example.com", password) })
        tablet.repo.signIn(url, "anna@example.com", "new password 1")
        tablet.syncOk()
        assertEquals(setOf("Kept", "Offline on tablet"), tablet.titles)

        assertEquals("wrong_credentials", code { tablet.repo.deleteAccount("nope nope nope") })
        tablet.repo.deleteAccount("new password 1")
        assertNull(tablet.state.account)
        assertTrue(tablet.titles.isEmpty())
        assertEquals("wrong_credentials", code { phone().repo.signIn(url, "anna@example.com", "new password 1") })
    }

    @Test
    fun `a forgotten password is reset by e-mail and nothing is lost`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        assertEquals(EmailStatus(pending = "anna@example.com"), anna.state.account!!.email)
        val confirmation = link("anna@example.com", "confirm")
        confirm(confirmation)
        assertEquals("bad_link", code { confirm(confirmation) })
        anna.add("Kept", image = picture)
        anna.syncOk()
        assertEquals(EmailStatus("anna@example.com"), anna.state.account!!.email)
        anna.add("Offline")

        val new = phone()
        new.repo.requestReset(url, "Anna@example.com ")
        new.restart()
        assertEquals(ResetRequest(url, "anna@example.com"), new.state.resetRequest)
        assertFalse("anna" in new.store.values.toString())
        val token = link("anna@example.com", "reset")
        assertEquals("bad_link", code { confirm(token) })
        assertEquals("bad_link", code { new.repo.resetPassword(url, "anna@example.com", "0".repeat(64), "new password 1") })
        assertEquals("link_of_other_account", code { new.repo.resetPassword(url, "eve@example.com", token, "new password 1") })
        new.repo.resetPassword(url, "anna@example.com", token, "new password 1")
        assertNull(new.state.resetRequest)
        assertEquals("bad_link", code { new.repo.resetPassword(url, "anna@example.com", token, "new password 2") })
        assertEquals("wrong_credentials", code { new.repo.signIn(url, "anna@example.com", password) })
        new.repo.signIn(url, "anna@example.com", "new password 1")
        new.syncOk()
        assertArrayEquals(picture, new.repo.image(new.coupon("Kept").id))

        // The other phone has to sign in again and keeps what was not uploaded yet.
        assertFalse(anna.repo.sync())
        anna.repo.signIn(url, "anna@example.com", "new password 1")
        anna.syncOk()
        assertEquals(setOf("Kept", "Offline"), anna.titles)

        // On a phone with another account, the link is refused.
        val ben = phone().also { it.register("ben") }
        ben.repo.requestReset(url, "anna@example.com")
        assertEquals("link_of_other_account", code { ben.repo.resetPassword(url, "anna@example.com", link("anna@example.com", "reset", 2), "new password 3") })
    }

    @Test
    fun `resetting works even if the address was never confirmed`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        anna.add("Kept")
        anna.syncOk()
        val new = phone()
        new.repo.requestReset(url, "anna@example.com")
        new.repo.resetPassword(url, "anna@example.com", link("anna@example.com", "reset"), "new password 1")
        new.repo.signIn(url, "anna@example.com", "new password 1")
        assertEquals(setOf("Kept"), new.titles)
        assertEquals(EmailStatus("anna@example.com"), new.state.account!!.email)
    }

    @Test
    fun `the old address counts until the new one is confirmed`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        phone().register("ben")
        confirm(link("anna@example.com", "confirm"))
        assertEquals("wrong_credentials", code { anna.repo.setEmail("new@example.com", "wrong password") })
        assertEquals("email_taken", code { anna.repo.setEmail("ben@example.com", password) })
        assertThrows(InvalidEmail::class.java) { runBlocking { anna.repo.setEmail("new@example.com\r\nBcc: eve@example.com", password) } }
        anna.repo.setEmail("typo@example.com", password)
        val typo = link("typo@example.com", "confirm")
        anna.repo.requestReset(url, "typo@example.com")
        anna.repo.requestReset(url, "anna@example.com")
        val reset = link("anna@example.com", "reset")
        anna.repo.setEmail("new@example.com", password)
        anna.repo.resendConfirmation()
        assertEquals("bad_link", code { confirm(typo) })
        confirm(link("new@example.com", "confirm", 2))
        anna.syncOk()
        assertEquals(EmailStatus("new@example.com"), anna.state.account!!.email)
        assertEquals("bad_link", code { anna.repo.resetPassword(url, "anna@example.com", reset, "new password 1") })
        phone().repo.signIn(url, "new@example.com", password)
        val sent = server.mails.listFiles()!!.map { it.readText() }
        assertTrue(sent.none { "To: typo@example.com" in it && "page=reset" in it })
        assertEquals(1, sent.count { "To: anna@example.com" in it && "was changed" in it })
    }

    @Test
    fun `an account is deleted without the app, and nothing of others is lost`() = runBlocking {
        val (anna, ben, group) = family()
        anna.repo.createGroup("Alone")
        val alone = anna.state.groups.single { it.name == "Alone" }.id
        anna.add("Private", image = picture)
        anna.add("In no common group", alone)
        anna.add("From Anna", group, picture)
        anna.syncOk()
        ben.syncOk()

        val api = ApiClient(url)
        api.call("requestDeletion") { put("email", JsonPrimitive("nobody@example.com")) }
        api.call("requestDeletion") { put("email", JsonPrimitive("anna@example.com")) }
        val token = link("anna@example.com", "delete")
        confirm(link("anna@example.com", "confirm")) // does not invalidate other links to the same address
        assertEquals("bad_link", code { ben.repo.resetPassword(url, "anna@example.com", token, "new password 1") })
        api.call("finishDeletion") { put("token", JsonPrimitive(token)) }
        assertEquals("bad_link", code { api.call("finishDeletion") { put("token", JsonPrimitive(token)) } })
        assertEquals("wrong_credentials", code { phone().repo.signIn(url, "anna@example.com", password) })
        database("foreach (['vaults' => 2, 'items' => 1, 'images' => 1, 'users' => 1, 'emails' => 1, 'members' => 2] as \$t => \$n) if (\$p->query(\"SELECT COUNT(*) FROM \$t\")->fetchColumn() != \$n) exit(1);")

        // Ben keeps the group and its coupons, and can do everything with it.
        ben.syncOk()
        assertEquals(setOf("From Anna"), ben.titles)
        assertTrue(ben.state.groups.single().owned)
        val other = phone()
        other.repo.signIn(url, "ben@example.com", password)
        assertNull(other.coupon("From Anna").updatedBy)
        ben.repo.delete(ben.coupon("From Anna").id)
        ben.syncOk()
        ben.repo.deleteGroup(group)
        assertFalse(anna.repo.sync())
        assertEquals("coupons on the phone stay", 3, anna.titles.size)
    }

    @Test
    fun `strangers cannot use the reset`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        confirm(link("anna@example.com", "confirm"))
        // Unknown addresses get the same answer, but no mail.
        assertEquals(ApiClient(url).call("requestReset") { put("email", JsonPrimitive("anna@example.com")) },
            ApiClient(url).call("requestReset") { put("email", JsonPrimitive("nobody@example.com")) })
        val token = link("anna@example.com", "reset")
        assertTrue(server.mails.listFiles()!!.none { "nobody" in it.readText() })
        assertFalse(link("anna@example.com", "confirm") == token)

        // A link expires after an hour.
        database("\$p->exec('UPDATE links SET created_at = created_at - 3601');")
        assertEquals("bad_link", code { anna.repo.resetPassword(url, "anna@example.com", token, "new password 1") })

        // Someone who can only write to the database can neither forge a link nor redirect the spare key.
        val forged = "ab".repeat(32)
        database("\$p->prepare('INSERT INTO links VALUES (?,?,?,?,?)')->execute([hash('sha256', '$forged'), 1, 'reset', 'anna@example.com', time()]);")
        assertEquals("bad_link", code { anna.repo.resetPassword(url, "anna@example.com", forged, "new password 1") })
        database("\$p->exec(\"UPDATE emails SET email = 'eve@example.com'\");")
        val before = server.mails.listFiles()!!.size
        ApiClient(url).call("requestReset") { put("email", JsonPrimitive("eve@example.com")) }
        Thread.sleep(500)
        assertEquals(before, server.mails.listFiles()!!.size)
        server.mayLog = "reset_key in config.php has changed"

        assertEquals(listOf(null, null, null, null, "too_many_attempts"), (1..5).map { code { anna.repo.requestReset(url, "flood@example.com") } })
    }

    @Test
    fun `the pages behind the links show no secrets and are not cached`() {
        for (page in listOf("reset", "confirm", "delete")) {
            val connection = java.net.URL("$url/index.php?page=$page").openConnection() as java.net.HttpURLConnection
            assertEquals(200, connection.responseCode)
            assertTrue(connection.getHeaderField("Content-Security-Policy").startsWith("default-src 'none'"))
            assertEquals("no-store", connection.getHeaderField("Cache-Control"))
            assertTrue("page" in connection.inputStream.use { it.readBytes().decodeToString() })
        }
    }

    @Test
    fun `mails and pages are in the language of the phone`() = runBlocking {
        fun page(language: String?) = (java.net.URL("$url/index.php?page=delete").openConnection() as java.net.HttpURLConnection)
            .apply { language?.let { setRequestProperty("Accept-Language", it) } }.inputStream.use { it.readBytes().decodeToString() }
        for (german in listOf("de", "de-CH,de;q=0.9,en;q=0.8", "fr-CH, de;q=0.7, en;q=0.3")) assertTrue(german, "Konto löschen" in page(german))
        for (english in listOf(null, "en-US,en;q=0.9,de;q=0.8", "fr-DE", "sv")) assertTrue("$english", "Delete account" in page(english))

        val before = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale("de", "CH"))
            phone().register("anna")
        } finally {
            java.util.Locale.setDefault(before)
        }
        confirm(link("anna@example.com", "confirm"))
        val mail = server.mails.listFiles()!!.single().readText()
        assertTrue(mail, "Bitte bestätige" in mail && "Subject: Voucherie: =?UTF-8?B?" in mail)
    }

    @Test
    fun `strangers are kept out`() = runBlocking {
        assertEquals("bad_registration_code", code { phone().repo.register(url, "guess", "eve@example.com", password) })
        val (anna, _, group) = family()
        assertEquals("email_taken", code { phone().register("anna") })
        val eve = phone().also { it.register("eve") }
        val coupon = anna.repo.save(null, group, CouponData("Shared"), picture, pdf())
        anna.syncOk()
        val token = account(eve).token
        val api = ApiClient(url, token)
        val imageId = anna.coupon("Shared").data.imageId!!
        val documentId = anna.coupon("Shared").data.document!!.id
        fun attack(action: String, vararg fields: Pair<String, Any>) = runCatching {
            api.call(action) {
                fields.forEach { (k, v) -> if (v is Int) put(k, kotlinx.serialization.json.JsonPrimitive(v)) else put(k, kotlinx.serialization.json.JsonPrimitive(v.toString())) }
            }
        }.exceptionOrNull().let { (it as ApiException).code }
        assertEquals("not_found", attack("getImage", "id" to coupon, "imageId" to imageId))
        assertEquals("not_found", attack("getDocument", "id" to coupon, "documentId" to documentId))
        assertEquals("forbidden", attack("deleteItem", "id" to coupon, "vaultId" to group))
        for (vault in listOf(group, eve.state.privateVaultId)) {
            assertEquals("forbidden", attack("putDocument", "id" to coupon, "vaultId" to vault, "documentId" to Crypto.newId(), "data" to "AAAA"))
        }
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
            code { api.call("login") { put("username", kotlinx.serialization.json.JsonPrimitive("anna@example.com")); put("authKey", kotlinx.serialization.json.JsonPrimitive(Crypto.newKey().b64())) } }
        }
        assertEquals("wrong_credentials", codes[0])
        assertEquals("too_many_attempts", codes[11])
        assertEquals("too_many_attempts", code { phone().repo.signIn(url, "anna@example.com", password) })
    }

    @Test
    fun `a contact with a swapped key is refused`() = runBlocking {
        val anna = phone().also { it.register("anna") }
        phone().register("ben")
        assertThrows(KeyMismatch::class.java) { runBlocking { anna.repo.findUser(ContactCode("ben@example.com", Crypto.newKey())) } }
        assertFalse(anna.repo.findUser("ben@example.com").verified)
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
