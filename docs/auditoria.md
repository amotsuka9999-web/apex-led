# Auditoria de código e segurança: achados, correções e testes

Auditoria feita sobre o código em `14f0930` (leitura estática, sem hardware). Depois dela, as correções foram refeitas sobre a
arquitetura multi-fita do `main`. Este arquivo liga cada achado ao que mudou e ao teste que o protege.

Itens de backend (webhooks, RLS, rotas admin, IDOR, XSS, upload, prompt injection) **não se aplicam**: o app não tem backend,
não declara permissão de internet, não usa WebView e não chama LLM.

## Alta

| # | Achado | Correção | Teste que protege |
|---|---|---|---|
| 1 | PWM desconhecido/NaN ou tensão inválida virava "uso 0%" = **verde** | `SafetyEngine.validate`: PWM não estimável, tensão fora de 0,75×vazia…1,25×cheia, valores não finitos/negativos/absurdos → `INVALID_DATA` (âmbar) com motivo (`FaultReason`) | `SafetyEngineTest` (nanPwm…, zeroVoltage…, halfVoltage…, randomizedInputsNeverProduceGreen…) |
| 2 | Ponte WheelLog aceitava broadcast **forjado** | `BridgeFilter`: remetente = pacote do WheelLog (Android 14+), campos obrigatórios, valores/saltos impossíveis; contador de descartes na UI | `BridgeFilterTest` |
| 3 | Fita **mantém a última cor** se o app morre / o BLE cai | Não tem solução só por software. Mitigado: alerta (vibração + notificação + banner) em ~2 s (`AlertTracker`/`Alerter`), reconexão automática, `autoConnectWheel` ao reabrir, aviso inicial e README; `disconnectLed`/`stopAll` devolvem a fita ao estado manual **antes** de cortar o BLE | `AlertTrackerTest` |
| 4 | Exceção/corrida derrubava o app ou matava o laço de segurança | `SafetyEngine.updateOrFault` (exceção → âmbar); laço com `try/catch` por ciclo; `CoroutineExceptionHandler` no escopo; decoders `@Synchronized` | `SafetyEngineFailSafeTest`, `DecodersRobustnessTest` (corrida reset/feed, ruído aleatório) |

## Média

| # | Achado | Correção | Teste |
|---|---|---|---|
| 5 | "Fita ok" mostrado com o controlador **simulado** | `AppGraph.ledUi` deriva da configuração + permissão + link BLE real; nunca "ok" sem falar com o SP621E | (UI/estado; coberto por revisão — ver "Não coberto") |
| 6 | Atualizações de estado não atômicas | `MutableStateFlow.update {}` em `AppGraph.update`, `Sp621eController`, `FakeLedController` | `LedStateConcurrencyTest` |
| 7 | `GattClient`: callbacks de GATT antigo, RSSI acumulando, reconexão sem feedback | Geração por conexão, timeout de 15 s, uma cadeia de RSSI, erros em português (`GattErrors`), `Failed` após 6 tentativas | `BridgeFilterTest.gattErrors…` (parcial: o GATT em si exige hardware) |
| 8 | Status "Roda ok" com a roda calada | `WheelHealth` (conectado **e** dados frescos) | `WheelHealthTest` |
| 9 | Escala de tensão da roda não configurável / sem plausibilidade | `WheelProfile.voltageScale` (1,00 = automático do `main`) + `voltagePlausible` | `WheelProfileTest`, `SettingsCodecTest` |
| 10 | Campos aceitavam `NaN`/`Infinity`/valores absurdos | `NumberField` com faixa; `WheelProfile.sanitized()` em execução e ao carregar; `validationIssues()` no editor; codec ignora não finitos | `WheelProfileTest`, `SettingsCodecTest` |

## Baixa

Editor de faixas sem reordenar durante o arrasto; leitura do DataStore com `try/catch`; "Parar" não reinicia o serviço;
`allowBackup=false`; notificação privada na tela de bloqueio; Veteran rejeita `len` absurdo; `btsnoop_gatt.py` limita o tamanho
do registro; períodos de pisca nunca zero; permissão de Bluetooth reavaliada ao voltar ao app; teste R→G→B restaura a cor anterior.

## Segunda rodada: verificação independente (adversarial)

Um verificador separado tentou **quebrar** as correções (fuzz de 40 mil casos no motor, concorrência, ruído em decoders, ataques ao
filtro da ponte, configs extremas). Resultado: **não achou nenhum caminho para o motor mostrar verde com dado inválido**, e achou
12 falhas menores, todas corrigidas e agora cobertas por testes de regressão (`*RegressionAdversarialTest`):

| Achado | Correção |
|---|---|
| `SafetyConfig` com `NaN`/`Infinity`/valores extremos deixava o motor em "uso NaN" (verde em degraus) ou desligava o modo Velocidade | `SafetyConfig.sanitized()` aplicado **a cada ciclo** no motor |
| Carimbo de tempo no futuro (ou overflow) nunca "envelhecia": amostra congelada ficava NORMAL | Idade calculada com `subtractExact`; carimbo > 1 s à frente = parado |
| `batteryPercent` `NaN`/infinito silenciava o aviso de bateria ou lançava exceção | Dado inválido (falha âmbar); curva de bateria do perfil limitada a 0–100 % |
| PWM negativo virava "zero" (verde) | Vale a magnitude da carga |
| Gotway: PWM de hardware **congelava** quando os frames 0x07 paravam | Expira em 2 s e volta à estimativa; aceita 0 % depois de visto PWM ≠ 0 |
| Controlador: comando de **ordem de cor** se perdia se a escrita falhasse (UI dizia GRB, fita ficava em RGB) | Comandos únicos não enviados voltam à fila |
| Ponte: `com.cooper.wheellog.evil` passava (pacotes não são hierárquicos); `Int.MIN_VALUE`; velocidade ausente vira 0 | Lista exata de pacotes; `hasSpeed` obrigatório; `MIN_VALUE` rejeitado |
| `WheelProfile`: validação não acusava `NaN`; curva de bateria sem limites; `sanitized()` não idempotente | Corrigidos |
| `disconnectLed`/trocar para fita simulada deixavam a fita presa na última cor | Devolve o estado manual, espera o envio e só então corta o BLE |
| `GattClient`: falha ao ativar notificações contava como "conectado"; erro inesperado parava a reconexão | Falha do descritor → nova tentativa; reconexão protegida |
| Decoders: um único pacote enorme custava tempo quadrático | Entrada limitada aos últimos 512/1024 bytes |
| Laço de segurança com exceção deixava a fita congelada | Em exceção, todas as fitas mostram a falha (âmbar) |

Limite que permanece (documentado): na ponte WheelLog em **Android < 14** a origem do broadcast não é verificável; um broadcast
completo e plausível de outro app pode passar. O app avisa na tela. No Android 14+ só o pacote do WheelLog é aceito.

## Não coberto por teste automático
- Tudo que exige hardware: GATT real, escrita com resposta no SP621E, taxa de 10 Hz, memória da fita.
- Compose (a UI compila e passa no lint, mas ninguém a viu rodando num aparelho).
- Comportamento do Android 17 com serviços em primeiro plano e broadcasts implícitos.
Veja [testes-em-campo.md](testes-em-campo.md).
