# ENET Probe — Android

Android-клиент пробы. Повторяет логику `cmd/probe`:

- WebSocket `/{ws|wss}://host:port/probe`, авторизация `Authorization: Bearer <token>`;
- бинарные кадры protobuf (`proto/api.proto`): `Hello` → `Check` → `CheckResult`;
- keepalive-пинги отправляет сервер, клиент отвечает `pong` автоматически;
- каждая проверка выполняется Go-ядром (xray-core) из корневого `mobile/` через gomobile;
- автоматический реконнект с линейным backoff (2 с … 30 с);
- постоянный foreground service (`specialUse`) с wake/wifi lock и автозапуском.

## Структура

```
app/
  app/                         Android-модуль
    src/main/java/net/enet/probe/
      MainActivity.kt          Compose UI
      ProbeService.kt          foreground service
      ProbeClient.kt           WebSocket + пул проверок
      Wire.kt                  protobuf-кодек под proto/api.proto
      ProbeStore.kt            общий StateFlow (сервис ↔ UI)
      Settings.kt              SharedPreferences
      Notifications.kt         каналы и уведомления
      BootReceiver.kt          автозапуск
      GoCheck.kt               фасад над gomobile
  go/                          отдельный Go-модуль с одним пакетом bridge
    bridge/probe.go            RunCheck → github.com/epipe-vpn/enet/mobile
  scripts/build-aar.sh         Go → app/app/libs/probe.aar
```

`go/go.mod` содержит `replace github.com/epipe-vpn/enet => ../..`, поэтому
корневой модуль и `mobile/` не меняются — приложение только читает их.

## Сборка

Нужны JDK 17+, Android SDK (platform 35, build-tools 35), NDK 27, Go и gomobile.

```bash
# 1) Go-ядро → AAR
./scripts/build-aar.sh

# 2) APK
./gradlew :app:assembleDebug
# → app/build/outputs/apk/debug/app-debug.apk
```

Установка:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Фон

- foreground service типа `specialUse` — не ограничен лимитом `dataSync`
  (6 ч/сутки на Android 15) и не убивается при сворачивании;
- `PARTIAL_WAKE_LOCK` + `WIFI_MODE_FULL_HIGH_PERF` (отключается в настройках);
- `START_STICKY` + сохранённый флаг «работала» — поднимается после kill;
- автозапуск по `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED`;
- запрос исключения из оптимизации батареи;
- уведомление с живой статистикой и кнопкой «Стоп».

## Протокол

Поля и номера строго из `proto/api.proto`. При изменении `.proto` правим `Wire.kt`:

```
Envelope    1=Hello  2=Check  3=CheckResult
Hello       1=app_version 2=os 3=arch
Check       1=target 2=id
CheckResult 1=id 2=duration_ms 3=error
```
