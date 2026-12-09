package com.example

import com.example.data.QrCodeFrameDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tahtadaki program (pardus/qr.js) karekodu kendi uretir; tabletin okuyucusu onu cozebilmeli.
 * Vektorler: node tools/qr-vektor-uret.js (her surum 1-6 x her maske 0-7, ayrica otomatik maske secimi).
 */
class QrCrossTest {
  @Test
  fun desktopQrEncoder_decodesWithTabletReader() {
    val text = javaClass.classLoader!!.getResource("qr_vektorleri.txt")!!.readText(Charsets.UTF_8)
    val lines = text.lines().filter { it.isNotBlank() }
    assertTrue(lines.size >= 72)
    val versions = HashSet<Int>()
    val masks = HashSet<Int>()
    for (line in lines) {
      val parts = line.split('\t')
      val expected = String(java.util.Base64.getDecoder().decode(parts[0]), Charsets.UTF_8)
      val rows = parts[3].split('/')
      val matrix = Array(rows.size) { r -> BooleanArray(rows[r].length) { c -> rows[r][c] == '1' } }
      assertEquals("surum " + parts[1] + " maske " + parts[2], expected, QrCodeFrameDecoder.decodeQrMatrix(matrix))
      versions += parts[1].toInt()
      masks += parts[2].toInt()
      // Kamera yolu: goruntuye cizilip ikili goruntuden de cozulebilmeli
      if (parts[2] == "-1") {
        val scale = 6
        val quiet = 4
        val n = (matrix.size + 2 * quiet) * scale
        val img = BooleanArray(n * n)
        for (y in 0 until n) for (x in 0 until n) {
          val my = y / scale - quiet
          val mx = x / scale - quiet
          img[y * n + x] = my in matrix.indices && mx in matrix.indices && matrix[my][mx]
        }
        assertEquals("goruntu surum " + parts[1], expected, QrCodeFrameDecoder.decodeFromBinaryImage(img, n, n))
      }
    }
    assertEquals((1..6).toSet(), versions)
    assertTrue(masks.containsAll((0..7).toSet()))
  }
}
