# 夜寶語音喚醒（P1+P2+P3）

兩支 App，同一個 repo、同一把 debug 簽名：

- **Kiosk Muse**（`:app`）：桌面待機。新增「關螢幕喚醒」開關（預設關）、
  喚醒詞選擇（Hey Muse／夜寶）、麥克風由誰聽（Kiosk／小幫手）。
- **夜寶小幫手**（`:helper`）：常駐聽「夜寶」→ 回「我在」→ 系統語音辨識
  （zh-TW）一句 → 經 muse-gadget-everywhere 自動化廣播送進 Muse →
  系統 TTS 唸回覆。旁人靜音開關開啟時不開口。

喚醒詞引擎：sherpa-onnx keyword spotting（中文模型），關鍵詞「夜寶」，
模型與 AAR 由 GitHub Actions build 時從官方 release 抓取，不進 git
（見 `.github/workflows/build.yml`）。

## 麥克風所有權

兩支同時常駐會搶麥克風，所以二選一：

- Kiosk 設定「麥克風由誰聽」選 Kiosk：Kiosk 聽喚醒詞，小幫手不錄音。
- 選小幫手：Kiosk 釋放麥克風（通話時自動拿回），小幫手聽「夜寶」。
- 小幫手的「麥克風由小幫手聽」開關會同步通知 Kiosk。

## 安裝與設定（XZP）

1. 裝新版 Kiosk Muse APK（覆蓋安裝，保留配對與設定）。
2. 裝夜寶小幫手 APK，允許麥克風與通知權限。
3. 在 muse-gadget-everywhere：Device → Settings → Automation →
   開「Allow other apps to message Muse」→ 複製 Automation key →
   Save settings → 回 Home 按 Start service。
4. 開夜寶小幫手，把 Automation key 貼進「貼上 Automation key」欄位，
   點「存金鑰」。金鑰只存在手機（AndroidKeyStore 加密）。
5. 點「送出測試」先驗證廣播通路，再點「開始聽『夜寶』」。
6. Kiosk 設定：開「關螢幕喚醒」；喚醒詞選「夜寶」或維持 Hey Muse；
   麥克風由誰聽依使用方式選。
7. 開機後：點通知「點按啟動夜」／「點按啟動夜寶小幫手」一次
   （Android 14 限制，麥克風前景服務不能開機自動建立）。

## 注意

- 常駐聽喚醒詞會耗電，插電待機為主；關螢幕喚醒預設關，要用再開。
- 通話 404 未開通前，Kiosk 喚醒進通話畫面仍會卡；小幫手走文字廣播繞開。
- 聲紋（只認本人聲音）第一版沒有，靠喚醒詞＋開關＋旁人靜音。

## Build 說明

sherpa-onnx AAR 與 KWS 模型由 `:kws` 的 `fetchSherpaOnnx` Gradle
任務在 build 時從官方 release 抓取並驗 SHA-256，所以現有
GitHub Actions workflow 不用改就能 build 兩支 APK
（`./gradlew assembleDebug` 會一起 build `:helper`）。

但現有 workflow 只上傳 Kiosk APK artifact。要讓小幫手 APK 也
上傳，需手動在 `.github/workflows/build.yml` 的 Upload 步驟後加：

```yaml
      - name: Upload helper debug APK
        uses: actions/upload-artifact@v4
        with:
          name: yebao-helper-debug-apk
          path: helper/build/outputs/apk/debug/helper-debug.apk
          if-no-files-found: error
```

（Muse GitHub App 沒有 workflows 權限，無法代推 workflow 檔；
在 GitHub 網頁上編輯該檔貼上上面一段即可，或給 App workflows 權限。）
