package apexled.data.ble

/** Traduz códigos de status do GATT do Android em mensagens úteis para o usuário final. */
object GattErrors {
    fun describe(status: Int): String = when (status) {
        0 -> "Conexão encerrada"
        5, 15 -> "O dispositivo exige pareamento ($status)"
        8 -> "Dispositivo fora de alcance ou desligado (tempo esgotado)"
        19, 22 -> "O dispositivo encerrou a conexão"
        34, 62 -> "Falha ao estabelecer a conexão — interferência ou distância ($status)"
        133 -> "Falha de conexão (133). Aproxime-se do dispositivo; se persistir, desligue e ligue o Bluetooth do celular"
        257 -> "Falha interna do Bluetooth do Android (257)"
        else -> "Erro de Bluetooth (código $status)"
    }
}
