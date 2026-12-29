package com.tapscanner.verify

import com.tapscanner.app.DocPipeline
import com.tapscanner.app.QuadDetect
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.io.File

/**
 * 「像不像扫描全能王」的量化对账：把真实照片跑完整链路（检测 → 矫正 → 增强），
 * 按档位各出一张成品，并打印纸面亮度分布。
 *
 * 为什么要有它：用户拿扫描全能王比，肉眼一句「不像」没法改。把两边的纸面亮度分布摊开：
 * 竞品效果图 p50=255、85% 像素 ≥240、p5=68（纸是纯白、字是黑的）——
 * 我们的「智能高清」如果 p50 只有 200 多，就是「像张照片而不像扫描件」的量化解释。
 */
private const val SIDE = 1600

fun main(args: Array<String>) {
  nu.pattern.OpenCV.loadLocally()
  val root = File(if (args.isNotEmpty()) args[0] else "qa-out/photos")
  val outDir = File(root, "out")
  outDir.mkdirs()
  val photos = root.listFiles { f ->
    f.isFile && !f.name.startsWith("ref-") && f.extension.lowercase() in setOf("jpg", "jpeg", "png")
  }?.sortedBy { it.name } ?: emptyList()
  if (photos.isEmpty()) {
    println("没有照片：把真实拍摄的图片放进 ${root.path} 再跑")
    return
  }
  val ref = File(root, "ref-camscanner.jpg")
  if (ref.exists()) {
    val m = Imgcodecs.imread(ref.path, Imgcodecs.IMREAD_GRAYSCALE)
    println("竞品效果图 ${ref.name}: ${stats(m)}")
    m.release()
  }
  for (file in photos) {
    val original = Imgcodecs.imread(file.path, Imgcodecs.IMREAD_COLOR)
    if (original.empty()) continue
    val small = resize(original, 1200)
    val gray = Mat()
    Imgproc.cvtColor(small, gray, Imgproc.COLOR_BGR2GRAY)
    val result = QuadDetect.detect(small, gray, light = false)
    val quad = QuadDetect.orderCorners(
      QuadDetect.toPixels(result.points, original.cols().toDouble(), original.rows().toDouble())
    )
    var warp = DocPipeline.warp(original, quad, SIDE)
    val trimmed = DocPipeline.trimToPaper(warp)
    if (trimmed != null) {
      println("   trim: ${warp.cols()}×${warp.rows()} → ${trimmed.cols()}×${trimmed.rows()}")
      warp.release()
      warp = trimmed
    }
    println("== ${file.name}（${warp.cols()}×${warp.rows()}）")
    for (mode in listOf("hd", "enhance", "gray", "bw")) {
      val opts = DocPipeline.presetFor(mode)
      val enhanced = DocPipeline.enhance(warp.clone(), opts)
      val path = File(outDir, "${file.nameWithoutExtension}-$mode.jpg").path
      Imgcodecs.imwrite(path, enhanced)
      val g = Mat()
      Imgproc.cvtColor(enhanced, g, Imgproc.COLOR_BGR2GRAY)
      println("   %-8s %s".format(mode, stats(g)))
      g.release()
      enhanced.release()
    }
    warp.release(); gray.release(); small.release(); original.release()
  }
}

/** 纸面亮度分布：median / p5 / %≥240 / %≤80 —— 和竞品效果图同一把尺子 */
private fun stats(gray: Mat): String {
  val resized = resize(gray, 400)
  val hist = LongArray(256)
  val bytes = ByteArray(resized.rows() * resized.cols())
  resized.get(0, 0, bytes)
  for (b in bytes) hist[b.toInt() and 0xFF]++
  val n = bytes.size.toLong()
  fun pct(p: Double): Int {
    var acc = 0L
    val need = (n * p).toLong()
    for (v in 0..255) { acc += hist[v]; if (acc >= need) return v }
    return 255
  }
  var ge240 = 0L
  var le80 = 0L
  for (v in 0..255) {
    if (v >= 240) ge240 += hist[v]
    if (v <= 80) le80 += hist[v]
  }
  resized.release()
  return "p50=%3d p5=%3d p95=%3d  ≥240:%4.1f%%  ≤80:%4.1f%%".format(
    pct(0.5), pct(0.05), pct(0.95), ge240 * 100.0 / n, le80 * 100.0 / n
  )
}

private fun resize(src: Mat, maxSide: Int): Mat {
  val longest = maxOf(src.cols(), src.rows())
  if (longest <= maxSide) return src.clone()
  val s = maxSide.toDouble() / longest
  val dst = Mat()
  Imgproc.resize(
    src, dst,
    Size(maxOf(1, Math.round(src.cols() * s).toInt()).toDouble(), maxOf(1, Math.round(src.rows() * s).toInt()).toDouble()),
    0.0, 0.0, Imgproc.INTER_AREA
  )
  return dst
}
