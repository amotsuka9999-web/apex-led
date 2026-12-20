package apexled.app.alerts

import apexled.core.WheelHealth

/** Situações que o piloto precisa saber mesmo sem olhar o app. */
enum class AppAlert(val message: String, val priority: Int) {
    LED_LINK_LOST("Fita desconectada: as luzes NÃO refletem a margem agora", 3),
    WHEEL_FAILED("Sem conexão com a roda: fita em estado de falha (âmbar)", 2),
    WHEEL_NO_DATA("A roda parou de enviar dados: fita em estado de falha (âmbar)", 2),
    MARGIN_EXHAUSTED("Margem esgotada: reduza a velocidade", 1),
}

/**
 * Decide quais alertas estão ativos. Só vale enquanto a segurança está controlando a fita ([driving]); a falha da fita
 * tem uma tolerância ([ledGraceMs]) para não alarmar em oscilações curtas de sinal. Lógica pura.
 */
class AlertTracker(private val ledGraceMs: Long = 2_000) {
    private var ledProblemSince = Long.MIN_VALUE

    fun update(nowMs: Long, driving: Boolean, ledProblem: Boolean, health: WheelHealth, flashing: Boolean): Set<AppAlert> {
        if (!driving) { ledProblemSince = Long.MIN_VALUE; return emptySet() }
        if (ledProblem) { if (ledProblemSince == Long.MIN_VALUE) ledProblemSince = nowMs } else ledProblemSince = Long.MIN_VALUE
        return buildSet {
            if (ledProblemSince != Long.MIN_VALUE && nowMs - ledProblemSince >= ledGraceMs) add(AppAlert.LED_LINK_LOST)
            when (health) {
                WheelHealth.FAILED -> add(AppAlert.WHEEL_FAILED)
                WheelHealth.NO_DATA -> add(AppAlert.WHEEL_NO_DATA)
                else -> Unit
            }
            if (flashing) add(AppAlert.MARGIN_EXHAUSTED)
        }
    }
}
