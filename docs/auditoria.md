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

## Não coberto por teste automático
- Tudo que exige hardware: GATT real, escrita com resposta no SP621E, taxa de 10 Hz, memória da fita.
- Compose (a UI compila e passa no lint, mas ninguém a viu rodando num aparelho).
- Comportamento do Android 17 com serviços em primeiro plano e broadcasts implícitos.
Veja [testes-em-campo.md](testes-em-campo.md).
