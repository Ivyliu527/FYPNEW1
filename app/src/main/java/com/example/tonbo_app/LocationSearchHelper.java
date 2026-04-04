package com.example.tonbo_app;

import android.content.Context;
import android.text.TextUtils;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

/**
 * 地點搜索工具：基於 LocationService（高德 POI）封裝，輸入關鍵詞返回前 N 個候選。
 */
public class LocationSearchHelper {
    private static final String TAG = "LocationSearchHelper";

    public static class LocationCandidate {
        public String name;
        public String address;
        public double latitude;
        public double longitude;
    }

    public interface SearchCallback {
        void onResult(List<LocationCandidate> candidates, String error);
    }

    private final LocationService locationService;

    public LocationSearchHelper(Context context) {
        this.locationService = new LocationService(context);
    }

    /**
     * 優先使用周邊搜索（需定位）；若定位失敗則自動降級為關鍵詞搜索（無需定位）。
     */
    public void searchTopCandidates(String keyword, int limit, SearchCallback callback) {
        if (callback == null) return;
        if (TextUtils.isEmpty(keyword)) {
            callback.onResult(new ArrayList<>(), "empty keyword");
            return;
        }
        try {
            locationService.searchNearbyPOIs(keyword, (pois, error) -> {
                if (error != null && isLocationRelatedError(error)) {
                    Log.w(TAG, "searchNearbyPOIs 定位失敗，降級為關鍵詞搜索: " + error);
                    locationService.searchByKeyword(keyword, (textPois, textError) -> {
                        if (textError != null) {
                            Log.w(TAG, "searchByKeyword error: " + textError);
                            callback.onResult(new ArrayList<>(), textError);
                            return;
                        }
                        callback.onResult(toCandidates(textPois, limit), null);
                    });
                    return;
                }
                if (error != null) {
                    Log.w(TAG, "searchNearbyPOIs error: " + error);
                    callback.onResult(new ArrayList<>(), error);
                    return;
                }
                callback.onResult(toCandidates(pois, limit), null);
            });
        } catch (Exception e) {
            Log.e(TAG, "searchTopCandidates exception: " + e.getMessage());
            callback.onResult(new ArrayList<>(), e.getMessage());
        }
    }

    private boolean isLocationRelatedError(String error) {
        if (error == null) return false;
        return error.contains("無法獲取位置") || error.contains("无法获取位置")
                || error.contains("需要位置權限") || error.contains("需要位置权限");
    }

    private List<LocationCandidate> toCandidates(List<LocationService.POICandidate> pois, int limit) {
        List<LocationCandidate> result = new ArrayList<>();
        if (pois != null) {
            for (LocationService.POICandidate p : pois) {
                if (p == null) continue;
                LocationCandidate c = new LocationCandidate();
                c.name = p.name;
                c.address = p.address;
                c.latitude = p.lat;
                c.longitude = p.lng;
                result.add(c);
                if (result.size() >= limit) break;
            }
        }
        return result;
    }
}

