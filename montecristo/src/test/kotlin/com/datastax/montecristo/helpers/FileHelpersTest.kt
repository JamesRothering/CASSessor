package com.datastax.montecristo.helpers

import org.assertj.core.api.Assertions.assertThat
import org.junit.Test
import java.nio.file.Files

class FileHelpersTest {

    @Test
    fun aFileThatIsNotThereDoesNotExistOnAnyJava() {
        // File("") counts as the current directory from Java 24 on, and then "exists"
        val node = Files.createTempDirectory("node").toFile()
        val file = FileHelpers.getFile(node, listOf("os/os", "os.txt"))
        assertThat(file.exists()).isFalse()
        assertThat(file).isEqualTo(java.io.File(node, "os/os"))
        node.deleteRecursively()
    }

    @Test
    fun theFirstNameThatIsThereIsFound() {
        val node = Files.createTempDirectory("node").toFile()
        java.io.File(node, "os.txt").writeText("Ubuntu")
        assertThat(FileHelpers.getFile(node, listOf("os/os", "os.txt")).readText()).isEqualTo("Ubuntu")
        node.deleteRecursively()
    }
}
