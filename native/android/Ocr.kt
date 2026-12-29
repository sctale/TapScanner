package com.tapscanner.app

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 端侧文字识别（v0.3.0）。
 *
 * 扫描全能王把「扫出来的图」变成「能搜、能复制、能导出成文档的文字」——这一步缺了，
 * 扫描件就只是一张照片。这里用 ML Kit 的中文识别器（模型内置在 APK 里、离线、不上传），
 * 识别的是**成品页**（切边、矫正、提白之后的那张），不是原始照片 ——
 * 边角被切掉、阴影没摊平时，识别率明显更低。
 *
 * 三件必须守住的事：
 *   1. **失败不拖累主链路**：OCR 是锦上添花，识别不出来就返回空串，绝不能让「出图」也跟着失败；
 *   2. **超时**：ML Kit 的 task 在某些图上会拖很久（模糊 + 满页小字）。等 20 秒就放弃，
 *      免得把原生那条单线程队列堵死（所有缺角页和后续页都排在它后面）；
 *   3. **不把识别器建在错误的线程上**：`TextRecognition.getClient` 一次建好复用，
 *      close 只在进程结束 / 明确要释放时调（这里不调，App 生命周期内一直有效）。
 */
object Ocr {

  private const val WAIT_SECONDS = 20L

  private val recognizer: TextRecognizer by lazy {
    TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
  }

  /**
   * 识别一张图里的文字。返回按行拼接的纯文本；识别不到内容时返回空串。
   * 抛 [PipelineError] 只用于「文件不存在」这种调用方该知道的错误，其余一律尽量降级成空串。
   */
  fun recognize(context: Context, path: String): String {
    val clean = path.removePrefix("file://")
    val file = File(clean)
    if (!file.exists()) throw PipelineError(ScanErrors.DECODE, "文件不存在：$clean")
    return try {
      val image = InputImage.fromFilePath(context, Uri.fromFile(file))
      val result = Tasks.await(recognizer.process(image), WAIT_SECONDS, TimeUnit.SECONDS)
      sanitize(result.text)
    } catch (t: Throwable) {
      // 识别器没初始化出来 / 超时 / 图片读不了 —— 都只让这一页「没有文字」，不影响扫描本身
      ""
    }
  }

  /** ML Kit 的原始输出里常混着多余的空白行和全角空格；清一下，界面上才好读 */
  private fun sanitize(raw: String): String =
    raw.lines()
      .map { it.replace('\u3000', ' ').trimEnd() }
      .joinToString("\n")
      .replace(Regex("\n{3,}"), "\n\n")
      .trim()
}
