package com.axelsarassamit.gx12

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files

class FunTileCachePolicyTest {
    @Test fun writesReplaceOnlyAfterTemporaryContentsAreComplete() {
        val dir=Files.createTempDirectory("fun-tiles").toFile()
        try {
            val target=java.io.File(dir,"fun-tile-1_2_3.png")
            target.writeBytes(byteArrayOf(1,2,3))
            assertTrue(FunTileCachePolicy.writeAtomically(target,byteArrayOf(4,5,6)))
            assertArrayEquals(byteArrayOf(4,5,6),target.readBytes())
            assertFalse(java.io.File(target.path+".tmp").exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun prunesOldestOnlyFromRideDeckTileCache() {
        val dir=Files.createTempDirectory("fun-tiles").toFile()
        try {
            val a=java.io.File(dir,"fun-tile-a.png").apply{writeText("a");setLastModified(1)}
            val b=java.io.File(dir,"fun-tile-b.png").apply{writeText("b");setLastModified(2)}
            java.io.File(dir,"other.png").writeText("keep")
            FunTileCachePolicy.prune(dir,1)
            assertFalse(a.exists());assertTrue(b.exists());assertTrue(java.io.File(dir,"other.png").exists())
        } finally { dir.deleteRecursively() }
    }
}
