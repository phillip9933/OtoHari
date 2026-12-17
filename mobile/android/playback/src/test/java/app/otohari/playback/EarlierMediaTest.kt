package app.otohari.playback

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class EarlierMediaTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun acceptsAnAliasedAppRootButRejectsNestedLinksAndOtherApps() {
        val root = temp.newFolder("data")
        val alias = Files.createSymbolicLink(File(temp.root, "user").toPath(), root.toPath()).toFile()
        val other = temp.newFile("other.db")
        for (path in listOf("databases/dn-manual-downloads.db", "no_backup/dn-offline/account/companions.db")) {
            val database = File(root, path)
            database.parentFile!!.mkdirs()
            database.createNewFile()
            assertEquals(database, checkedEarlierDatabase(root, database))
            assertEquals(database, checkedEarlierDatabase(alias, File(alias, path)))
            Files.delete(database.toPath())
            Files.createSymbolicLink(database.toPath(), other.toPath())
            assertThrows(IllegalArgumentException::class.java) { checkedEarlierDatabase(alias, File(alias, path)) }
        }
        Files.createSymbolicLink(File(root, "redirect").toPath(), temp.root.toPath())
        assertThrows(IllegalArgumentException::class.java) { checkedEarlierDatabase(alias, File(alias, "redirect/other.db")) }
        assertThrows(IllegalArgumentException::class.java) { checkedEarlierDatabase(alias, other) }
    }
}
