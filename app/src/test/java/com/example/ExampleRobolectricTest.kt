package com.example

import com.example.audio.ModelConfig
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleRobolectricTest {

  private fun locateProjectFile(relativeToApp: String): File {
    val candidates = listOf(
      File(relativeToApp),
      File("app/$relativeToApp"),
    )
    return candidates.firstOrNull { it.exists() } ?: candidates.first()
  }

  @Test
  fun appName_stringResource_isSafaaArabic() {
    val stringsXml = locateProjectFile("src/main/res/values/strings.xml")
    assertTrue("strings.xml should exist", stringsXml.exists())
    val content = stringsXml.readText()
    assertTrue(
      "Expected Arabic app_name 'صفاء' in strings.xml",
      content.contains("<string name=\"app_name\">صفاء</string>"),
    )
  }

  @Test
  fun modelConfig_assetJson_loadsValidMdxNetConfiguration() {
    val configFile = locateProjectFile("src/main/assets/model_config.json")
    assertTrue("model_config.json should exist", configFile.exists())
    val config = ModelConfig.fromJson(configFile.readText())
    assertEquals("Kim_Vocal_2", config.modelName)
    assertEquals(44100, config.sampleRate)
    assertTrue(config.chunkSamples > 0)
  }
}
