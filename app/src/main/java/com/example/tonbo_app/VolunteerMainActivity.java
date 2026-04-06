package com.example.tonbo_app;

import android.content.Intent;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

public class VolunteerMainActivity extends BaseAccessibleActivity {

    private TextView titleText;
    private TextView subtitleText;
    private Button enterAssistanceButton;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_volunteer_main);

        titleText = findViewById(R.id.volunteer_title);
        subtitleText = findViewById(R.id.volunteer_subtitle);
        enterAssistanceButton = findViewById(R.id.volunteer_enter_button);

        titleText.setText(getString(R.string.volunteer_home_title));
        subtitleText.setText(getString(R.string.volunteer_home_subtitle));
        enterAssistanceButton.setText(getString(R.string.volunteer_enter_assistance));

        enterAssistanceButton.setOnClickListener(v -> {
            vibrationManager.vibrateClick();
            Intent intent = new Intent(this, InstantAssistanceActivity.class);
            intent.putExtra("language", currentLanguage);
            startActivity(intent);
        });
    }

    @Override
    protected void announcePageTitle() {
        if (ttsManager != null) {
            ttsManager.speak(getString(R.string.volunteer_home_title), getString(R.string.volunteer_home_title), true);
        }
    }
}
