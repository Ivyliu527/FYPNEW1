package com.example.tonbo_app;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

public class RoleSelectionActivity extends AppCompatActivity {

    private static final String PREF_NAME = "TonboRole";
    private static final String KEY_ROLE = "role";

    @Override
    protected void attachBaseContext(Context newBase) {
        LocaleManager localeManager = LocaleManager.getInstance(newBase);
        Context context = localeManager.updateResources(newBase, localeManager.getCurrentLanguage());
        super.attachBaseContext(context);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_role_selection);

        TextView titleText = findViewById(R.id.role_title);
        Button visuallyImpairedButton = findViewById(R.id.button_user_role);
        Button volunteerButton = findViewById(R.id.button_volunteer_role);

        titleText.setText(getString(R.string.role_selection_title));
        visuallyImpairedButton.setText(getString(R.string.role_user));
        volunteerButton.setText(getString(R.string.role_volunteer));

        visuallyImpairedButton.setOnClickListener(v -> {
            saveRole("user");
            startActivity(new Intent(this, MainActivity.class));
            finish();
        });

        volunteerButton.setOnClickListener(v -> {
            saveRole("volunteer");
            startActivity(new Intent(this, VolunteerMainActivity.class));
            finish();
        });
    }

    private void saveRole(String role) {
        SharedPreferences preferences = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
        preferences.edit().putString(KEY_ROLE, role).apply();
    }
}
