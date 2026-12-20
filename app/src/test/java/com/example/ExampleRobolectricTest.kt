package com.example

import java.io.File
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
  fun playerLayout_usesTextureViewToPreventBlackScreen() {
    val layoutFile = locateProjectFile("src/main/res/layout/view_safaa_player.xml")
    assertTrue("view_safaa_player.xml should exist", layoutFile.exists())
    val xml = layoutFile.readText()
    assertTrue(
      "Expected PlayerView to enforce surface_type=texture_view",
      xml.contains("app:surface_type=\"texture_view\""),
    )
    assertTrue(
      "Expected PlayerView to disable default controller",
      xml.contains("app:use_controller=\"false\""),
    )
  }
}
