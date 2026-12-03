package com.qql2.condense.haptic

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.view.View

/**
 * 触感的唯一入口。
 *
 * 为什么要有这一层：Android 的触感 API 分了四代，能力差异极大，
 * 而**同一句「振一下」在四代上是四种代码**。散落在各处必然写错版本判断。
 *
 * 选型顺序（能用低代就不用高代，兼容性优先）：
 * 1. `performHapticFeedback(HapticFeedbackConstants.*)` —— 无权限、语义化（CONFIRM/REJECT…）、
 *    系统会按用户设置与机型自动处理，**首选**。
 * 2. `VibrationEffect.createPredefined(CLICK/TICK)` —— 需要 VIBRATE 权限。
 * 3. `BasicEnvelopeBuilder`（API 36+）—— 唯一能表达「强度随手指位移连续变化」的 API，
 *    抽屉跟手阻尼靠它。
 * 4. `VibrationEffect.startComposition().addPrimitive(...)`（API 30+）—— 落点、甩动。
 *
 * 所有方法都不抛异常：触感失败（没马达、用户关了）不该影响业务。
 */
object Haptics {

    /**
     * 上膛那一下的时长（ms）。
     *
     * 70ms：这台机器上系统自己的长按反馈是 35ms / strength 2000，摸得到；
     * 我们的 PRIMITIVE_CLICK（100ms，走的是另一套预定义波形）反而几乎无感。
     * 所以用「够长的一次性波形」压在 70ms——比系统长按更明确，又不至于像通知。
     */
    private const val ARM_MS = 70L

    /** 设备有没有真马达。`getDefaultVibrator` 在没有马达的设备上也返回非 null 对象，必须问 hasVibrator。 */
    fun hasVibrator(context: Context): Boolean = runCatching {
        vibrator(context)?.hasVibrator() == true
    }.getOrDefault(false)

    /** 有振幅控制的机型才能表达「强弱」；否则任何非零振幅都会被拉满。 */
    fun hasAmplitudeControl(context: Context): Boolean = runCatching {
        vibrator(context)?.hasAmplitudeControl() == true
    }.getOrDefault(false)

    /** envelope（波形包络）只有 API 36+ 支持，而且不是所有 36 机型都有。 */
    fun supportsEnvelope(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT < 36) return false
        vibrator(context)?.areEnvelopeEffectsSupported() == true
    }.getOrDefault(false)

    private fun vibrator(context: Context): Vibrator? = runCatching {
        if (Build.VERSION.SDK_INT >= 31) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)
                ?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }.getOrNull()

    /**
     * 动作成功 / 确认（认可节点、抽屉吸附落定）。
     * 这个常量 API 30 才有；低版本退回 `LONG_PRESS`（虽然语义不同，但它是全版本最接近的「确认」感）。
     */
    fun confirm(view: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    /** 动作被拒绝 / 失败。API 30+ 有专门的 REJECT。 */
    fun reject(view: View) {
        if (Build.VERSION.SDK_INT >= 30) {
            view.performHapticFeedback(HapticFeedbackConstants.REJECT)
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    /**
     * 长按「上膛」的那一下（S166c）：手指按住够久，菜单已经就绪、等松手。
     *
     * 两次都失败过的写法，别再退回去：
     * 1. `HapticFeedbackConstants.CONFIRM` —— 这台机器（RMX3357 / realme）只映射
     *    TICK / CLICK，CONFIRM 是**空响**：dumpsys 里查不到任何一次。
     * 2. `PRIMITIVE_CLICK, scale=1.0` —— 真发出去了（dumpsys 里有记录），但弱到
     *    感觉不到。用户连按八次都说「没有震动」。
     *
     * 现在用**满振幅 + 50ms** 的一次性波形：不求细腻，只求一定摸得到。
     * 上膛是整条长按交互里唯一的「可以松手了」信号，它宁可粗一点也不能被错过。
     */
    fun armReady(context: Context) {
        val v = vibrator(context) ?: return
        if (!hasVibrator(context)) return
        runCatching {
            v.vibrate(VibrationEffect.createOneShot(ARM_MS, 255))
        }.onFailure {
            // 个别机型对 amplitude 参数挑剔，退回最轻的一档，别让手感整条断掉
            tick(context)
        }
    }

    /** 区间切换（横滑换页、档位换档）。API 34+ 才有 SEGMENT_TICK。 */
    fun segmentTick(view: View) {
        if (Build.VERSION.SDK_INT >= 34) {
            view.performHapticFeedback(HapticFeedbackConstants.SEGMENT_TICK)
        } else {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    /**
     * 抬起/落点这种「轻点一下」的触感，用预定义 TICK。
     *
     * 不查 `areEffectsSupported`：官方文档明确说常量在没有设备优化实现时会走**平台标准兜底**，
     * 那个查询只用于「想不想利用设备特调」，我们不需要区分。少一个分支也少一个出错点。
     */
    fun tick(context: Context) {
        val v = vibrator(context) ?: return
        if (!hasVibrator(context)) return
        runCatching {
            v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
        }
    }

    /**
     * 四档评分的触感：强度随档位递增（忘了最轻、太简单最重）。
     *
     * 档位是「量」，用强度区分——一次性的 CONFIRM 表达不了「我评的是哪一档」。
     * PRIMITIVE_* 组合是 API 30+；低版本没有振幅原语，退化为普通 TICK
     * （听不出档位，但至少有「评上了」的确认）。
     */
    fun ratingTick(context: Context, level: Int) {
        val v = vibrator(context) ?: return
        if (!hasVibrator(context)) return
        val scale = when (level.coerceIn(0, 3)) {
            0 -> 0.4f
            1 -> 0.6f
            2 -> 0.8f
            else -> 1.0f
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 30) {
                v.vibrate(
                    VibrationEffect.startComposition()
                        .addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, scale)
                        .compose(),
                )
            } else {
                v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
            }
        }
    }

    /**
     * 跟手阻尼（抽屉拖动时按越界比例给强度）。
     *
     * API 36 用 envelope：intensity 随 [intensity] 变化，sharpness 固定中等，
     * 这样「拖得越远，反馈越强」是连续的——一次性振动表达不了这个。
     * 低版本降级成一次 TICK（能听懂「过线了」，但听不出「过了多少」）。
     */
    fun dragResistance(context: Context, intensity: Float) {
        val clamped = intensity.coerceIn(0f, 1f)
        if (clamped <= 0.01f) return
        val v = vibrator(context) ?: return
        if (!hasVibrator(context)) return

        if (supportsEnvelope(context)) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 36) {
                    val effect = VibrationEffect.BasicEnvelopeBuilder()
                        .setInitialSharpness(0.4f)
                        .addControlPoint(clamped, 0.6f, 24)
                        .addControlPoint(0f, 0.4f, 32)
                        .build()
                    v.vibrate(effect)
                }
            }.onFailure {
                // envelope 在个别机型上会抛（参数边界），退化成一次 tick，别让手感断掉
                tick(context)
            }
            return
        }
        tick(context)
    }
}
