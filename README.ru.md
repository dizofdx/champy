<p align="center">
  <a href="README.md">English</a> · <strong>Русский</strong>
</p>

<img src="icon.svg" width="84" alt="Chumpy" />

# Chumpy (custom-build)

Кастомный форк **[ChumpyXray/Chumpy](https://github.com/ChumpyXray/Chumpy)** — Android VPN-клиента на базе Xray в стиле Material Design 3 Expressive. Собирается из ветки `custom-build` (на базе upstream `c858a09`, 76 коммитов поверх `v0.11.313`).

[![Release](https://img.shields.io/github/v/release/dizofdx/champy?style=flat-square&label=Release)](https://github.com/dizofdx/champy/releases/latest)
[![Platform](https://img.shields.io/badge/Android-8.0%2B%20(API%2026)-3DDC84?style=flat-square)](https://developer.android.com/)
[![Kotlin](https://img.shields.io/badge/Kotlin-Android-7F52FF?style=flat-square)](https://kotlinlang.org/)
[![License](https://img.shields.io/github/license/dizofdx/champy?style=flat-square)](LICENSE)

> **О форке.** Здесь публикуются подписанные сборки с дополнительными функциями поверх оригинального Chumpy. По багам самого Chumpy обращайтесь в [ChumpyXray/Chumpy Issues](https://github.com/ChumpyXray/Chumpy/issues). Для Windows на чистом Rust см. [champy_pc](https://github.com/dizofdx/champy_pc).

<!-- Скриншоты: добавляйте чистые кадры (без личных данных, URL подписок и IP) -->

## Что добавлено в `custom-build` (`v0.11.316-custom.1`)

- **Расширенные адаптивные Android-виджеты (`2×1`, `4×1`, `4×2`):** нативные `RemoteViews` XML с `SizeF`-брейкпоинтами под Smart Launcher, прямой запуск `PendingIntent.getForegroundService` и прозрачная trampoline Activity для разрешений/синхронизации конфига, остаток дней и трафика из `subscription-userinfo` (для безлимитных тарифов прогресс-бар скрыт), скорость ↓/↑ (единый снимок, троттлинг 2,5 с при включённом экране) и пинг с ручным обновлением. Оригинальный `OrbWidget` (`2×2`) сохранён.
- **Тумблер разъединения конфигов (`spec #DIR`):** переключатель в *«Настройки → Подключение»* и в шапке списка серверов; плоский список всех конфигов из всех подписок и групп с бейджем источника, ограничением параллельности массового пинга до 6 потоков и плавным скроллом.
- **Автопереключение Wi-Fi ↔ Мобильная сеть (`remix #expiemember`):** мониторинг только физических сетей (`NET_CAPABILITY_NOT_VPN`), debounce 3 с, выбор целевых серверов (включая «Не менять») и безопасный сброс удалённого слота.
- **Исправление плитки Quick Settings:** строгие монохромные векторные иконки `24×24 dp` без обрезки, прямой старт `ChumpyVpnService` из `:core` без кросс-процессного hop и синхронизация состояния через `TileService.requestListeningState()`.

## Скачивание и установка

Выберите APK под архитектуру устройства в [Releases](https://github.com/dizofdx/champy/releases/latest):

| Файл | Устройство | Размер |
| :--- | :--- | :--- |
| `champy-v0.11.316-custom.1-arm64-v8a-release.apk` | Современные Android-смартфоны и планшеты | ~14,98 МБ |
| `champy-v0.11.316-custom.1-armeabi-v7a-release.apk` | 32-битные ARM-устройства | ~15,56 МБ |
| `champy-v0.11.316-custom.1-x86_64-release.apk` | Эмуляторы и x86_64 | ~15,97 МБ |

**Подпись (`v0.11.316-custom.1`)**
- `applicationId`: `slop.miho.chumpy` · `versionCode`: `316` · `minSdk`: `26` · `targetSdk`: `37`
- Подписано собственным RSA-4096 ключом релиза (v2 + v3), `android:debuggable=false`
- SHA-256 сертификата: `96b747b9887248679d30007313680f82f496c19f58badb54d794b9d70abd944f`
- Перед установкой поверх официального Chumpy или старой debug-сборки удалите предыдущую версию из-за другой подписи.

## Требования и сборка

Требуется **Android 8.0 (API 26)+**.

```shell
./gradlew :app:assembleRelease
```

Номер сборки увеличивается автоматически из `build_number.properties`. Для подписи релиза используется `keystore.properties` в корне репозитория (не коммитится); без него применяется debug-ключ.

## Благодарности и лицензия

- Оригинальный проект: [ChumpyXray/Chumpy](https://github.com/ChumpyXray/Chumpy)
- [Xray-core](https://github.com/XTLS/Xray-core) + [AndroidLibXrayLite](https://github.com/2dust/AndroidLibXrayLite) — движок
- [v2rayNG](https://github.com/2dust/v2rayNG) — парсеры share-ссылок из пакета `fmt/` (Apache-2.0)
- [zxing](https://github.com/zxing/zxing) — сканирование QR
- [Material Symbols](https://fonts.google.com/material) — иконки
- [Twemoji](https://github.com/jdecked/twemoji) — флаги (CC-BY 4.0)

Лицензия: **MIT** — см. [LICENSE](LICENSE).
