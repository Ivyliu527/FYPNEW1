package com.example.tonbo_app;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

/**
 * 開始出行頁面：語音目的地輸入 + 確認 + 導航
 * 使用 VoiceCommandManager 識別（非原生 SpeechRecognizer）
 */
public class StartTravelActivity extends BaseAccessibleActivity {
    private static final String TAG = "StartTravel";
    private static final int PERMISSION_REQUEST_RECORD_AUDIO = 100;
    private static final int PERMISSION_REQUEST_LOCATION = 101;

    private TextView promptText;
    private TextView statusText;
    private EditText recognitionEdit;
    private Button confirmButton;
    private Button micButton;

    private VoiceCommandManager voiceCommandManager;
    private LocationService locationService;
    private LocationSearchHelper locationSearchHelper;
    private String pendingDestination = null;
    private boolean isListening = false;
    private boolean hasAnnouncedPageTitle = false;

    /** 當前 POI 候選，用於「第一個 / 第二個 / 第三個」選擇 */
    private java.util.List<LocationSearchHelper.LocationCandidate> currentCandidates = new java.util.ArrayList<>();
    /** 是否處於候選選擇階段（此時語音解析「第一個」等，而不是新的目的地） */
    private boolean waitingForCandidateSelection = false;

    /** 候選列表：按鈕 + 語音雙通道選擇 */
    private android.widget.LinearLayout layoutCandidates;
    private Button btnFirst;
    private Button btnSecond;
    private Button btnThird;
    private final Handler selectionHandler = new Handler(Looper.getMainLooper());
    private Runnable selectionTimeoutRunnable;
    private boolean isWaitingForSelection = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_start_travel);

        promptText = findViewById(R.id.prompt_text);
        statusText = findViewById(R.id.status_text);
        recognitionEdit = findViewById(R.id.recognition_edit);
        confirmButton = findViewById(R.id.confirm_button);
        micButton = findViewById(R.id.mic_button);

        layoutCandidates = findViewById(R.id.layoutCandidates);
        btnFirst = findViewById(R.id.btnFirst);
        btnSecond = findViewById(R.id.btnSecond);
        btnThird = findViewById(R.id.btnThird);

        if (btnFirst != null) {
            btnFirst.setOnClickListener(v -> selectCandidate(0));
        }
        if (btnSecond != null) {
            btnSecond.setOnClickListener(v -> selectCandidate(1));
        }
        if (btnThird != null) {
            btnThird.setOnClickListener(v -> selectCandidate(2));
        }

        android.widget.ImageButton backButton = findViewById(R.id.back_button);
        if (backButton != null) {
            backButton.setOnClickListener(v -> {
                vibrationManager.vibrateClick();
                if (ttsManager != null) ttsManager.stopSpeaking();
                if (isListening) {
                    voiceCommandManager.stopListening();
                    isListening = false;
                }
                finish();
            });
        }

        voiceCommandManager = VoiceCommandManager.getInstance(this);
        voiceCommandManager.setLanguage(currentLanguage);
        locationService = new LocationService(this);
        locationSearchHelper = new LocationSearchHelper(this);
        setupVoiceListener();
        updateLanguageUI();

        String destination = getIntent() != null ? getIntent().getStringExtra("destination") : null;
        if (!TextUtils.isEmpty(destination)) {
            recognitionEdit.setText(destination);
            recognitionEdit.setSelection(destination.length());
            statusText.setText(getLocalizedString("voice_status_recognized"));
        }

        micButton.setOnClickListener(v -> {
            vibrationManager.vibrateClick();
            if (isListening) {
                voiceCommandManager.stopListening();
                isListening = false;
                updateMicUI(false);
            } else {
                startListening();
            }
        });

        confirmButton.setOnClickListener(v -> {
            vibrationManager.vibrateClick();
            String dest = recognitionEdit != null ? recognitionEdit.getText().toString().trim() : "";
            if (TextUtils.isEmpty(dest)) {
                announceInfo(getLocalizedString("please_enter_destination"));
                return;
            }
            // 按下「確認」時同樣走候選搜索 + 確認流程
            startCandidateSearchFlow(dest);
        });

        // 本頁需要在 TTS 播報候選 / 提示結束後再開啟錄音，避免識別到自身 TTS 聲音
        if (ttsManager != null) {
            ttsManager.setOnSpeechCompleteListener(utteranceId -> {
                if (utteranceId == null) return;
                switch (utteranceId) {
                    case "LOCATION_CANDIDATES":
                        // 候選列表播報完畢，顯示按鈕 + 開始聽取「第一個 / 第二個 / 第三個」
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                this::showCandidateSelection,
                                500
                        );
                        break;
                    case "LOCATION_NO_MATCH":
                        // 未找到匹配，重新讓用戶說目的地
                        waitingForCandidateSelection = false;
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                this::startListening,
                                500
                        );
                        break;
                    case "LOCATION_SELECTION_REPROMPT":
                        // 「未聽懂，請說第一個第二個或第三個」播報完，重新進入選擇階段
                        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                this::startSelectionListeningSafely,
                                500
                        );
                        break;
                    case "LOCATION_SELECTION_CONFIRMED":
                        // 確認最終目的地後，走原有導航守衛邏輯
                        String finalDest = recognitionEdit != null ? recognitionEdit.getText().toString().trim() : "";
                        if (!TextUtils.isEmpty(finalDest)) {
                            performNavigationWithGuards(finalDest);
                        }
                        break;
                    default:
                        break;
                }
            });
        }
    }

    @Override
    protected void onDestroy() {
        waitingForCandidateSelection = false;
        isWaitingForSelection = false;
        currentCandidates.clear();
        if (selectionTimeoutRunnable != null) {
            selectionHandler.removeCallbacks(selectionTimeoutRunnable);
        }
        if (voiceCommandManager != null) voiceCommandManager.stopListening();
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (ttsManager != null) ttsManager.stopSpeaking();
        if (isListening) {
            voiceCommandManager.stopListening();
            isListening = false;
        }
        if (selectionTimeoutRunnable != null) {
            selectionHandler.removeCallbacks(selectionTimeoutRunnable);
        }
    }

    @Override
    protected void announcePageTitle() {
        if (!hasAnnouncedPageTitle && ttsManager != null) {
            hasAnnouncedPageTitle = true;
            ttsManager.speak("開始出行，請說出目的地，例如：我要去天水圍",
                    "Start travel. Please say your destination, for example: I want to go to Tin Shui Wai.",
                    true);
            new Handler(Looper.getMainLooper()).postDelayed(this::startListening, 2500);
        }
    }

    private boolean hasLocationPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void setupVoiceListener() {
        voiceCommandManager.setCommandListener(new VoiceCommandManager.ExtendedVoiceCommandListener() {
            @Override
            public void onTravelDestinationRecognized(TravelParseResult parseResult) {
                runOnUiThread(() -> {
                    // 候選選擇階段不再解析新的目的地
                    if (waitingForCandidateSelection) return;
                    if (parseResult == null || !parseResult.hasDestination()) return;
                    vibrationManager.vibrateSuccess();
                    isListening = false;
                    updateMicUI(false);
                    String raw = parseResult.destination;
                    statusText.setText("識別成功");
                    recognitionEdit.setText(raw);
                    recognitionEdit.setSelection(raw.length());
                    ttsSpeak("目的地已识别：" + raw);
                    // 識別到目的地後，自動進入候選搜索 + 確認流程
                    startCandidateSearchFlow(raw);
                });
            }

            @Override
            public void onCommandRecognized(String command, String originalText) {
                runOnUiThread(() -> {
                    isListening = false;
                    updateMicUI(false);
                    ttsSpeak("未听清目的地，请再说一次");
                });
            }

            @Override
            public void onTextRecognized(String text) {
                runOnUiThread(() -> {
                    // 若處於候選選擇階段，此時的語音內容是「第一個 / 第二個 / 第三個」
                    if (waitingForCandidateSelection) {
                        handleCandidateSelectionFromText(text);
                        return;
                    }

                    TravelParseResult parsed = voiceCommandManager.parseDestinationFromTravelPhrase(text);
                    if (parsed != null && parsed.hasDestination()) {
                        onTravelDestinationRecognized(parsed);
                        return;
                    }
                    isListening = false;
                    updateMicUI(false);
                    ttsSpeak("未听清目的地，请再说一次");
                });
            }

            @Override
            public void onListeningStarted() {
                runOnUiThread(() -> {
                    isListening = true;
                    updateMicUI(true);
                    statusText.setText("正在聆聽...");
                });
            }

            @Override
            public void onListeningStopped() {
                runOnUiThread(() -> {
                    isListening = false;
                    updateMicUI(false);
                });
            }

            @Override
            public void onError(String error) {
                runOnUiThread(() -> {
                    isListening = false;
                    updateMicUI(false);
                    ttsSpeak("未听清目的地，请再说一次");
                });
            }

            @Override
            public void onPartialResult(String partialText) {
                runOnUiThread(() -> statusText.setText("識別中: " + partialText));
            }

            @Override
            public void onContinuousCommandsRecognized(java.util.List<VoiceCommandManager.CommandPair> commands, String originalText) {
                runOnUiThread(() -> {
                    isListening = false;
                    updateMicUI(false);
                    ttsSpeak("未听清目的地，请再说一次");
                });
            }
        });
    }

    private void startListening() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ttsSpeak("请先授予录音权限");
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST_RECORD_AUDIO);
            return;
        }
        if (ttsManager != null) ttsManager.stopSpeaking();
        waitingForCandidateSelection = false;
        isWaitingForSelection = false;
        hideCandidateButtons();
        voiceCommandManager.startListening();
    }

    /**
     * 在候選選擇階段安全開啟語音識別：停止當前 TTS，保持狀態為 waitingForCandidateSelection。
     */
    private void startSelectionListeningSafely() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION_REQUEST_RECORD_AUDIO);
            return;
        }
        if (ttsManager != null) ttsManager.stopSpeaking();
        isListening = true;
        waitingForCandidateSelection = true;
        isWaitingForSelection = true;
        updateMicUI(true);
        voiceCommandManager.startListening();
    }

    private void updateMicUI(boolean listening) {
        if (micButton == null) return;
        if (listening) {
            micButton.setText("⏸️");
            micButton.setContentDescription("停止聆聽");
        } else {
            micButton.setText("🎤");
            micButton.setContentDescription("開始說話");
        }
    }

    private void ttsSpeak(String text) {
        if (ttsManager != null) ttsManager.speak(text, text, true);
    }

    /**
     * 顯示候選按鈕並啟動語音選擇 + 8 秒超時機制。
     */
    private void showCandidateSelection() {
        if (layoutCandidates != null) {
            layoutCandidates.setVisibility(android.view.View.VISIBLE);
        }
        isWaitingForSelection = true;
        waitingForCandidateSelection = true;

        startVoiceSelectionListening();

        if (selectionTimeoutRunnable != null) {
            selectionHandler.removeCallbacks(selectionTimeoutRunnable);
        }
        selectionTimeoutRunnable = () -> {
            if (isWaitingForSelection) {
                if (ttsManager != null) {
                    ttsManager.speak(
                            "I did not receive a response. Please say first, second, or third.",
                            "I did not receive a response. Please say first, second, or third.",
                            true
                    );
                }
                startVoiceSelectionListening();
            }
        };
        selectionHandler.postDelayed(selectionTimeoutRunnable, 8000);
    }

    private void hideCandidateButtons() {
        if (layoutCandidates != null) {
            layoutCandidates.setVisibility(android.view.View.GONE);
        }
    }

    private void startVoiceSelectionListening() {
        // 重新開始候選選擇階段的語音識別，並刷新超時計時
        startSelectionListeningSafely();
        if (selectionTimeoutRunnable != null) {
            selectionHandler.removeCallbacks(selectionTimeoutRunnable);
            selectionHandler.postDelayed(selectionTimeoutRunnable, 8000);
        }
    }

    private void stopVoiceListening() {
        if (voiceCommandManager != null) {
            voiceCommandManager.stopListening();
        }
        isListening = false;
        waitingForCandidateSelection = false;
        isWaitingForSelection = false;
        updateMicUI(false);
    }

    /**
     * 啟動「候選地點搜索 + 播報 + 語音選擇」流程。
     */
    private void startCandidateSearchFlow(String recognizedText) {
        if (TextUtils.isEmpty(recognizedText) || locationSearchHelper == null) return;

        waitingForCandidateSelection = false;
        isWaitingForSelection = false;
        currentCandidates.clear();
        updateStatus("正在搜索候選地點...");

        try {
            locationSearchHelper.searchTopCandidates(recognizedText, 3, (candidates, error) -> {
                runOnUiThread(() -> {
                    if (error != null) {
                        // 搜索異常：播報錯誤信息，提示稍後重試
                        if (ttsManager != null) {
                            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                    () -> ttsManager.speak(
                                            "抱歉，地點搜索出現問題，請稍後再試。",
                                            "Sorry, there was an error searching for locations. Please try again later.",
                                            true
                                    ),
                                    500
                            );
                        }
                        isListening = false;
                        updateMicUI(false);
                        return;
                    }

                    if (candidates == null || candidates.isEmpty()) {
                        statusText.setText("未找到匹配地點");
                        // 0 個結果：告知用戶並重新進入目的地聆聽
                        if (ttsManager != null) {
                            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                                    () -> ttsManager.speakWithId(
                                            "抱歉，沒有找到匹配的位置，請再說一次目的地。",
                                            "Sorry, I could not find any matching location. Please try again.",
                                            true,
                                            "LOCATION_NO_MATCH"
                                    ),
                                    500
                            );
                        }
                        isListening = false;
                        updateMicUI(false);
                        return;
                    }

                    currentCandidates.clear();
                    currentCandidates.addAll(candidates);
                    waitingForCandidateSelection = true;
                    isListening = false;
                    isWaitingForSelection = true;
                    updateMicUI(false);

                    speakCandidatesAndPrompt();
                });
            });
        } catch (Exception e) {
            if (ttsManager != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        () -> ttsManager.speak(
                                "抱歉，地點搜索出現問題，請稍後再試。",
                                "Sorry, there was an error searching for locations. Please try again later.",
                                true
                        ),
                        500
                );
            }
            isListening = false;
            updateMicUI(false);
        }
    }

    /**
     * TTS 播報候選列表：「共 N 個」「第一個」「第二個」「第三個」+ 提示怎麼說。
     */
    private void speakCandidatesAndPrompt() {
        if (currentCandidates.isEmpty() || ttsManager == null) return;

        int count = currentCandidates.size();
        if (count > 3) count = 3;

        StringBuilder zh = new StringBuilder();
        StringBuilder en = new StringBuilder();

        zh.append("我為你找到了").append(count).append("個結果。");
        en.append("I found ").append(count).append(count == 1 ? " result. " : " results. ");

        for (int i = 0; i < count; i++) {
            LocationSearchHelper.LocationCandidate c = currentCandidates.get(i);
            String name = c.name != null ? c.name : "";
            String address = c.address != null ? c.address : "";
            if (i == 0) {
                zh.append("第一個：").append(name);
                en.append("First: ").append(name);
            } else if (i == 1) {
                zh.append("。第二個：").append(name);
                en.append(". Second: ").append(name);
            } else {
                zh.append("。第三個：").append(name);
                en.append(". Third: ").append(name);
            }
            if (!TextUtils.isEmpty(address)) {
                zh.append("，").append(address);
                en.append(", ").append(address);
            }
        }

        zh.append("。請說第一個、第二個或第三個。");
        en.append(". Please say first, second, or third.");

        statusText.setText("請說明要選擇哪一個");

        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                () -> ttsManager.speakWithId(
                        zh.toString(),
                        en.toString(),
                        true,
                        "LOCATION_CANDIDATES"
                ),
                500
        );
    }

    /**
     * 從語音文本中解析用戶選擇的序號（0/1/2），支持中英文。
     */
    private int parseCandidateIndex(String text) {
        if (text == null) return -1;
        String normalized = text.toLowerCase();

        // 第一個
        if (normalized.contains("第一")
                || normalized.contains("第一个")
                || normalized.contains("1")
                || normalized.contains("one")
                || normalized.contains("first")) {
            return 0;
        }

        // 第二個
        if (normalized.contains("第二")
                || normalized.contains("第二个")
                || normalized.contains("2")
                || normalized.contains("two")
                || normalized.contains("second")) {
            return 1;
        }

        // 第三個
        if (normalized.contains("第三")
                || normalized.contains("第三个")
                || normalized.contains("3")
                || normalized.contains("three")
                || normalized.contains("third")) {
            return 2;
        }

        return -1;
    }

    /**
     * 處理「第一個 / 第二個 / 第三個」語音選擇。
     */
    private void handleCandidateSelectionFromText(String text) {
        if (currentCandidates.isEmpty()) {
            waitingForCandidateSelection = false;
            isWaitingForSelection = false;
            return;
        }

        if (!isWaitingForSelection) {
            return;
        }

        int index = parseCandidateIndex(text);
        if (index < 0 || index >= currentCandidates.size()) {
            // 未聽懂：按需求提示並重新進入選擇階段
            if (ttsManager != null) {
                new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                        () -> ttsManager.speakWithId(
                                "我沒有聽懂，請說第一個、第二個或第三個。",
                                "I did not understand. Please say first, second, or third.",
                                true,
                                "LOCATION_SELECTION_REPROMPT"
                        ),
                        500
                );
            }
            isListening = false;
            updateMicUI(false);
            return;
        }

        selectCandidate(index);
    }

    /**
     * 按鈕 / 語音統一處理候選選擇。
     */
    private void selectCandidate(int index) {
        if (!isWaitingForSelection) return;
        if (currentCandidates == null || index < 0 || index >= currentCandidates.size()) return;

        isWaitingForSelection = false;
        waitingForCandidateSelection = false;

        if (selectionTimeoutRunnable != null) {
            selectionHandler.removeCallbacks(selectionTimeoutRunnable);
        }

        stopVoiceListening();
        hideCandidateButtons();

        LocationSearchHelper.LocationCandidate selected = currentCandidates.get(index);
        String name = selected.name != null ? selected.name : "";
        String address = selected.address != null ? selected.address : "";
        String display = name + (TextUtils.isEmpty(address) ? "" : (" " + address));

        if (recognitionEdit != null) {
            recognitionEdit.setText(display);
            recognitionEdit.setSelection(display.length());
        }
        statusText.setText("已選擇目的地");

        if (ttsManager != null) {
            ttsManager.stopSpeaking();
            String zh = "好的，現在為你導航到 " + display;
            String en = "OK, navigating to " + display;
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                    () -> ttsManager.speakWithId(
                            zh,
                            en,
                            true,
                            "LOCATION_SELECTION_CONFIRMED"
                    ),
                    500
            );
        } else {
            // 無 TTS 時直接進行導航
            performNavigationWithGuards(display);
        }

        if (vibrationManager != null) {
            vibrationManager.vibrateClick();
        }
    }

    /**
     * 導航前守衛：跨區檢查 + 歧義 POI 處理
     */
    private void performNavigationWithGuards(String destination) {
        if (!hasLocationPermission()) {
            pendingDestination = destination;
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                    PERMISSION_REQUEST_LOCATION);
            return;
        }

        locationService.checkCrossRegion(destination, (isCrossRegion, error) -> {
            runOnUiThread(() -> {
                if (error != null) {
                    doStartNavigation(destination);
                    return;
                }
                if (isCrossRegion) {
                    ttsSpeak("当前位置与目的地不在同一地区，暂不支持跨境导航");
                    statusText.setText("暫不支持跨境導航");
                    return;
                }

                locationService.searchNearbyPOIs(destination, (pois, poiError) -> {
                    runOnUiThread(() -> {
                        if (poiError != null || pois == null || pois.isEmpty()) {
                            doStartNavigation(destination);
                            return;
                        }
                        LocationService.POICandidate nearest = pois.get(0);
                        String resolved = nearest.name + (nearest.address != null && !nearest.address.isEmpty() ? " " + nearest.address : "");
                        if (pois.size() > 1) {
                            ttsSpeak("将为您导航到最近的 " + destination);
                        }
                        doStartNavigation(resolved);
                    });
                });
            });
        });
    }

    private void doStartNavigation(String destination) {
        Intent intent = new Intent(this, NavigationActivity.class);
        intent.putExtra("destination", destination);
        intent.putExtra("language", currentLanguage != null ? currentLanguage : LocaleManager.getInstance(this).getCurrentLanguage());
        startActivity(intent);
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == PERMISSION_REQUEST_RECORD_AUDIO && grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            startListening();
        }
        if (requestCode == PERMISSION_REQUEST_LOCATION && grantResults.length > 0) {
            boolean granted = (grantResults[0] == PackageManager.PERMISSION_GRANTED) || (grantResults.length > 1 && grantResults[1] == PackageManager.PERMISSION_GRANTED);
            if (granted && pendingDestination != null) {
                performNavigationWithGuards(pendingDestination);
                pendingDestination = null;
            } else if (!granted) {
                pendingDestination = null;
                announceInfo(getLocalizedString("location_permission_denied"));
            }
        }
    }

    private void updateStatus(String status) {
        if (statusText != null) statusText.setText(status);
    }

    private void updateLanguageUI() {
        promptText.setText(getLocalizedString("say_destination_prompt"));
        statusText.setText(getLocalizedString("voice_status_ready"));

        // 根據當前語言本地化候選按鈕文本與無障礙描述
        String lang = LocaleManager.getInstance(this).getCurrentLanguage();
        if (btnFirst != null && btnSecond != null && btnThird != null) {
            if ("english".equals(lang)) {
                btnFirst.setText(getString(R.string.candidate_first_english));
                btnSecond.setText(getString(R.string.candidate_second_english));
                btnThird.setText(getString(R.string.candidate_third_english));
            } else if ("mandarin".equals(lang)) {
                btnFirst.setText(getString(R.string.candidate_first_mandarin));
                btnSecond.setText(getString(R.string.candidate_second_mandarin));
                btnThird.setText(getString(R.string.candidate_third_mandarin));
            } else {
                // 預設廣東話
                btnFirst.setText(getString(R.string.candidate_first_cantonese));
                btnSecond.setText(getString(R.string.candidate_second_cantonese));
                btnThird.setText(getString(R.string.candidate_third_cantonese));
            }

            // TalkBack 讀屏描述統一用描述字符串
            String firstDesc = getString(R.string.candidate_first_desc);
            String secondDesc = getString(R.string.candidate_second_desc);
            String thirdDesc = getString(R.string.candidate_third_desc);
            btnFirst.setContentDescription(firstDesc);
            btnSecond.setContentDescription(secondDesc);
            btnThird.setContentDescription(thirdDesc);
        }
    }

    private String getLocalizedString(String key) {
        String lang = LocaleManager.getInstance(this).getCurrentLanguage();
        switch (key) {
            case "say_destination_prompt":
                if ("english".equals(lang)) return "Please say where you want to go";
                return "mandarin".equals(lang) ? "请说出你要去的位置" : "請說出你要去的位置";
            case "voice_status_ready":
                if ("english".equals(lang)) return "Ready";
                return "mandarin".equals(lang) ? "就绪" : "就緒";
            case "voice_status_recognized":
                if ("english".equals(lang)) return "Recognized";
                return "mandarin".equals(lang) ? "已识别" : "已識別";
            case "confirm_depart":
                if ("english".equals(lang)) return "Confirm departure";
                return "mandarin".equals(lang) ? "确认出发" : "確認出發";
            case "please_enter_destination":
                if ("english".equals(lang)) return "Please enter destination";
                return "mandarin".equals(lang) ? "请输入目的地" : "請輸入目的地";
            case "location_permission_denied":
                if ("english".equals(lang)) return "Location permission denied, cannot start navigation";
                return "mandarin".equals(lang) ? "位置权限被拒绝，无法开始导航" : "位置權限被拒絕，無法開始導航";
            case "voice_status_getting_location":
                if ("english".equals(lang)) return "Getting location...";
                return "mandarin".equals(lang) ? "正在获取位置..." : "正在獲取位置...";
            case "voice_status_planning_route":
                if ("english".equals(lang)) return "Planning route...";
                return "mandarin".equals(lang) ? "正在规划路线..." : "正在規劃路線...";
            case "voice_status_navigating":
                if ("english".equals(lang)) return "Navigating...";
                return "mandarin".equals(lang) ? "导航中..." : "導航中...";
            case "voice_status_route_planned":
                if ("english".equals(lang)) return "Route planned";
                return "mandarin".equals(lang) ? "路线已规划" : "路線已規劃";
            default:
                return getString(R.string.app_name);
        }
    }
}
