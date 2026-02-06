# SBG-Arcus-payment-plugin

Платёжный плагин Set Retail 10 (Set API) для работы с внешним терминальным ПО ARCUS (`cashreg`).

## Что исправлено / важно

1. **RRN для возвратов/отмен**  
   В вашем логе `cheq.out` RRN не всегда печатается строкой `RRN:` — вместо этого терминал печатает **`Ссылка:`**.  
   Плагин теперь извлекает RRN из обеих форм:
   - `RRN: 123456789012`
   - `Ссылка: 123456789012`

2. **Дата/время в разных форматах**  
   Поддержаны варианты:
   - `Дата: 2026-02-05 18:44:08`
   - `Дата:05/02/26   Время:17:11:30`

3. **doPaymentCancel**  
   Исправлена сигнатура и обратный callback под актуальный `PaymentPlugin` API (`CancelRequest` + `PaymentCallback`).

## Как собрать

### Вариант A (рекомендуемый): обычный Maven (с репозиторием)

В `pom.xml` добавлены compile-time зависимости:
- `javax.inject:javax.inject` (scope `provided`)
- `org.slf4j:slf4j-api` (scope `provided`)

Команда сборки:
```bash
mvn clean package
```

### Вариант B: если у вас только JAR Set API локально

Если `set10pos-api` у вас не в Maven-репозитории, установите его:
```bash
mvn install:install-file -Dfile=PATH_TO/set10pos-api-0.0.0_DO_NOT_CHANGE_VERSION-SNAPSHOT.jar \
  -DgroupId=ru.crystals.pos -DartifactId=set10pos-api -Dversion=0.0.0_DO_NOT_CHANGE_VERSION-SNAPSHOT -Dpackaging=jar
```

## Настройка ARCUS (напоминание)

Плагин читает/ожидает, что `cashreg` создаёт в рабочей папке файлы:
- `rc.out` — код ответа
- `cheq.out` — чек (содержит `Ссылка:` или `RRN:`)

Пути, валюта, таймауты задаются в настройках интеграции (ExternalService) через `IntegrationProperties` (см. `PluginConfig`).

## Быстрая проверка RRN (по вашему примеру)

В `cheq.out`:
```
Ссылка: 181115112942
```

Это и есть RRN, который нужен для `o4` (универсальная отмена) и для возвратов.
