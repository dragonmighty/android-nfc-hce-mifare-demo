# NFC HCE / MIFARE Demo

物理MIFAREカードのUID読み取りと、Android HCEカードのAPDU認証を、1つのAndroidリーダーアプリで試すための実装です。カード役とリーダー役の2台のNFC対応Android端末を使います。

![MIFAREカードとAndroid HCEを扱うシステム構成図](docs/images/system-architecture.png)

## システム構成

```mermaid
flowchart LR
    M[MIFAREカード] -->|NFC-A / UID| R[Reader App]
    H[Android HCE<br/>Card App] -->|ISO-DEP / APDU| R
    R --> O[読み取り・認証結果]
```

リーダーアプリはNFC-Aターゲットを検出し、ISO-DEP通信が可能なら専用AIDを選択します。選択できたAndroid HCEカードにはチャレンジを送り、登録済み公開鍵で署名を検証します。それ以外の物理カードはUIDを表示します。

## モジュール

| モジュール | 役割 |
| --- | --- |
| `card-app` | Android HCEサービス、端末内鍵によるチャレンジ署名、カードIDの表示 |
| `reader-app` | MIFARE UID読み取り、HCE APDU通信、署名検証、結果表示 |
| `protocol` | 両アプリで共有するAPDU、認証データ、登録データの処理 |

## 必要な環境

- JDK 17
- Android SDK 35
- NFC/HCE対応Android端末（カード役）
- NFC Reader Mode対応Android端末（リーダー役）
- ADB

両アプリの最小AndroidバージョンはAPI 28です。

## ビルドとテスト

```sh
./gradlew build
```

デバッグAPKは次の場所に生成されます。

```text
card-app/build/outputs/apk/debug/card-app-debug.apk
reader-app/build/outputs/apk/debug/reader-app-debug.apk
```

端末を明示してインストールします。

```sh
adb -s <card-device> install -r card-app/build/outputs/apk/debug/card-app-debug.apk
adb -s <reader-device> install -r reader-app/build/outputs/apk/debug/reader-app-debug.apk
```

## デモの流れ

1. カード役でCard Appを起動し、表示された登録情報をReader Appへ登録します。
2. リーダー役でReader Appを起動して読み取り待機状態にします。
3. MIFAREカードをかざすと、読み取ったUIDと成功状態が表示されます。
4. カード役端末をかざすと、HCE認証結果とカードIDが表示されます。
5. 結果画面は約10秒後に待機状態へ戻り、続けてデモできます。

APDU、登録方法、状態遷移の詳細は[仕様書](specs/hce-reader-poc.md)にあります。

## 生成画像

構成図は画像生成機能で作成し、入力プロンプトをJSONで保存しています。

- [生成プロンプト](assets/imagegen/system-architecture.json)
- [仕上げ用プロンプト](assets/imagegen/system-architecture-edit.json)
