package com.exio.inkleaf.plugin

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginDescribeCacheTest {
    private val sampleDescribe =
        PluginDescribeResponse(
            feeds =
                listOf(
                    PluginFeedDescriptor(
                        id = "latest",
                        title = "最新更新",
                        filters =
                            listOf(
                                PluginFilterDescriptor(
                                    id = "sort",
                                    title = "排序",
                                    type = "select",
                                    options = listOf(PluginFilterOption("new", "最新发布")),
                                )
                            ),
                    )
                ),
            settings =
                listOf(
                    PluginSettingDescriptor(
                        id = "domain",
                        title = "域名",
                        defaultValue = "https://example.com",
                    )
                ),
        )

    @Test
    fun persistsDescribeAcrossCacheInstancesAndMatchesVersion() = runBlocking {
        val dir = Files.createTempDirectory("describe-cache-test").toFile()
        try {
            val writer = PluginDescribeCache(dir)
            writer.put("copy-manga", "1.2.0", sampleDescribe)

            val reader = PluginDescribeCache(dir)
            assertEquals(sampleDescribe, reader.get("copy-manga", "1.2.0"))
            assertNull(reader.get("copy-manga", "1.2.1"))
            assertNull(reader.get("copy-manga", ""))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun clearRemovesMemoryAndDiskEntries() = runBlocking {
        val dir = Files.createTempDirectory("describe-cache-clear-test").toFile()
        try {
            val cache = PluginDescribeCache(dir)
            cache.put("jm", "2.0.0", sampleDescribe)
            assertEquals(sampleDescribe, cache.get("jm", "2.0.0"))

            cache.clear("jm")

            assertNull(cache.get("jm", "2.0.0"))
            assertNull(PluginDescribeCache(dir).get("jm", "2.0.0"))
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ignoresAndDeletesCorruptDiskFile() = runBlocking {
        val dir = Files.createTempDirectory("describe-cache-corrupt-test").toFile()
        try {
            val cache = PluginDescribeCache(dir)
            cache.put("broken", "1.0.0", sampleDescribe)
            val file = dir.listFiles()!!.single()
            file.writeText("{not valid json")

            val freshReader = PluginDescribeCache(dir)
            assertNull(freshReader.get("broken", "1.0.0"))
            assertTrue(!file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
