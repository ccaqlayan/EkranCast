# EkranCast — Çalışma Kuralları

Bu depo hem bu bilgisayardan (Claude Code) hem de Google AI Studio'dan düzenlenir. İki taraf da bu kurallara uyar.

## Sürüm numarası (vX.Y.Z)
- Sürüm `app/build.gradle.kts` içinde tutulur: `versionName = "X.Y.Z"` ve `versionCode = X*10000 + Y*100 + Z` (ör. 1.0.7 → 10007).
- Her kod değişikliğinde en sağdaki sayı (Z) 1 artar: 1.0.1 → 1.0.2 → … → 1.0.99.
- Z 99'dan sonra sıfırlanır ve Y 1 artar: 1.0.99 → 1.1.0.
- Y 9 ve Z 99'dan sonra ikisi sıfırlanır ve X 1 artar: 1.9.99 → 2.0.0.
- `versionCode` her sürümde büyümek zorundadır; yoksa Android güncellemeyi kurmaz.

## Commit kuralı
- Commit mesajı sürümle başlar ve Türkçe yazılır: `vX.Y.Z: <Türkçe açıklama>`.
- Her değişiklik commit edilir ve GitHub'a (`main` dalı) gönderilir.
- Çalışmaya başlamadan önce `git pull` ile son hâl alınır; iki taraf aynı anda değişiklik yapmamalıdır.

## Dokunulmayacaklar
- `app/build.gradle.kts` içindeki `signingConfigs` ve `signingConfig` satırları (AI Studio için gerekli).
- `debug.keystore` ve `local.properties` depoya eklenmez (.gitignore'da).
