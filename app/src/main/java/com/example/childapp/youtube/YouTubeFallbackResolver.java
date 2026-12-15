package com.example.childapp.youtube;

import android.text.TextUtils;
import com.example.childapp.youtube.YouTubeModels.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

public final class YouTubeFallbackResolver {

    private YouTubeFallbackResolver() {}

    public static StreamBundle resolveFallbackBundle(String videoId) throws Exception {
        OkHttpClient client = VpnResilientNetwork.getSharedClient();

        // Strategy 1: Direct YouTube InnerTube ANDROID_VR / IOS Client
        try {
            StreamBundle b = tryInnerTubeClients(client, videoId);
            if (b != null && !b.qualities.isEmpty()) return b;
        } catch (Throwable ignored) {}

        // Strategy 2: Piped API Instances Fallback
        String[] pipedInstances = {
                "https://pipedapi.kavin.rocks",
                "https://pipedapi.tokhmi.xyz",
                "https://pipedapi.moomoo.me",
                "https://api.piped.yt"
        };
        for (String base : pipedInstances) {
            try {
                StreamBundle b = tryPipedApi(client, base, videoId);
                if (b != null && !b.qualities.isEmpty()) return b;
            } catch (Throwable ignored) {}
        }

        throw new Exception("All stream resolvers busy. Try switching VPN server or retry.");
    }

    private static StreamBundle tryInnerTubeClients(OkHttpClient client, String videoId) throws Exception {
        String[][] clients = {
                {"ANDROID_VR", "1.60.19", "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 12L; Quest 3 Build/SQ3A.220605.009.A1) gzip"},
                {"IOS", "19.45.4", "com.google.ios.youtube/19.45.4 (iPhone16,2; U; CPU iOS 18_1 like Mac OS X;)"}
        };

        for (String[] cfg : clients) {
            try {
                JSONObject ctxObj = new JSONObject();
                JSONObject clientObj = new JSONObject();
                clientObj.put("clientName", cfg[0]);
                clientObj.put("clientVersion", cfg[1]);
                clientObj.put("hl", "en");
                clientObj.put("gl", "US");
                ctxObj.put("client", clientObj);

                JSONObject bodyJson = new JSONObject();
                bodyJson.put("context", ctxObj);
                bodyJson.put("videoId", videoId);
                bodyJson.put("contentCheckOk", true);
                bodyJson.put("racyCheckOk", true);

                Request req = new Request.Builder()
                        .url("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                        .header("User-Agent", cfg[2])
                        .header("Content-Type", "application/json")
                        .post(RequestBody.create(bodyJson.toString(), MediaType.parse("application/json; charset=utf-8")))
                        .build();

                try (Response resp = client.newCall(req).execute()) {
                    if (!resp.isSuccessful() || resp.body() == null) continue;
                    JSONObject root = new JSONObject(resp.body().string());
                    JSONObject playability = root.optJSONObject("playabilityStatus");
                    if (playability != null && !"OK".equalsIgnoreCase(playability.optString("status"))) {
                        continue;
                    }

                    JSONObject details = root.optJSONObject("videoDetails");
                    String title = details != null ? details.optString("title", "YouTube Video") : "YouTube Video";
                    String channel = details != null ? details.optString("author", "YouTube") : "YouTube";
                    long durSec = details != null ? details.optLong("lengthSeconds", 0L) : 0L;
                    String desc = details != null ? details.optString("shortDescription", "") : "";
                    String thumb = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";

                    JSONObject streaming = root.optJSONObject("streamingData");
                    if (streaming == null) continue;

                    List<QualityOption> qualities = new ArrayList<>();
                    String bestAudioUrl = null;
                    String bestMuxedUrl = null;
                    String bestHdUrl = null;
                    String bestHdLabel = "720p";

                    JSONArray adaptive = streaming.optJSONArray("adaptiveFormats");
                    if (adaptive != null) {
                        for (int i = 0; i < adaptive.length(); i++) {
                            JSONObject f = adaptive.optJSONObject(i);
                            if (f == null) continue;
                            String url = f.optString("url", "");
                            String mime = f.optString("mimeType", "");
                            if (TextUtils.isEmpty(url)) continue;
                            if (mime.startsWith("audio/") && bestAudioUrl == null) {
                                bestAudioUrl = url;
                            }
                        }
                        for (int i = 0; i < adaptive.length(); i++) {
                            JSONObject f = adaptive.optJSONObject(i);
                            if (f == null) continue;
                            String url = f.optString("url", "");
                            String mime = f.optString("mimeType", "");
                            int height = f.optInt("height", 0);
                            if (TextUtils.isEmpty(url) || !mime.startsWith("video/mp4") || height <= 0) continue;
                            String label = height + "p";
                            qualities.add(new QualityOption(label, height, url, bestAudioUrl, false));
                            if (height >= 720 && bestHdUrl == null) {
                                bestHdUrl = url;
                                bestHdLabel = label;
                            }
                        }
                    }

                    JSONArray formats = streaming.optJSONArray("formats");
                    if (formats != null) {
                        for (int i = 0; i < formats.length(); i++) {
                            JSONObject f = formats.optJSONObject(i);
                            if (f == null) continue;
                            String url = f.optString("url", "");
                            int height = f.optInt("height", 360);
                            if (TextUtils.isEmpty(url)) continue;
                            qualities.add(0, new QualityOption(height + "p (Fast)", height, url, null, false));
                            if (bestMuxedUrl == null) bestMuxedUrl = url;
                        }
                    }

                    String hlsUrl = streaming.optString("hlsManifestUrl", "");
                    if (!TextUtils.isEmpty(hlsUrl)) {
                        qualities.add(new QualityOption("Auto (HLS)", 720, hlsUrl, null, true));
                    }

                    if (!qualities.isEmpty()) {
                        VideoItem hist = new VideoItem(
                                videoId, title, channel, "", thumb,
                                YouTubeBackend.formatDuration(durSec),
                                durSec, 0L, "", System.currentTimeMillis()
                        );
                        return new StreamBundle(
                                videoId, title, channel, "", desc, durSec,
                                qualities, bestAudioUrl,
                                new ArrayList<SubtitleOption>(),
                                new ArrayList<VideoItem>(),
                                bestHdUrl, bestHdLabel, bestMuxedUrl, bestAudioUrl,
                                hist
                        );
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    private static StreamBundle tryPipedApi(OkHttpClient client, String baseUrl, String videoId) throws Exception {
        Request req = new Request.Builder()
                .url(baseUrl + "/streams/" + videoId)
                .header("User-Agent", VpnResilientNetwork.USER_AGENT)
                .build();
        try (Response resp = client.newCall(req).execute()) {
            if (!resp.isSuccessful() || resp.body() == null) return null;
            JSONObject root = new JSONObject(resp.body().string());
            String title = root.optString("title", "YouTube Video");
            String channel = root.optString("uploader", "YouTube");
            String avatar = root.optString("uploaderAvatar", "");
            String thumb = root.optString("thumbnailUrl", "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg");
            String desc = root.optString("description", "");
            long durSec = root.optLong("duration", 0L);
            String hls = root.optString("hls", "");

            List<QualityOption> qualities = new ArrayList<>();
            String bestAudioUrl = null;
            JSONArray audioStreams = root.optJSONArray("audioStreams");
            if (audioStreams != null && audioStreams.length() > 0) {
                bestAudioUrl = audioStreams.getJSONObject(0).optString("url", null);
            }

            String bestMuxedUrl = null;
            JSONArray videoStreams = root.optJSONArray("videoStreams");
            if (videoStreams != null) {
                for (int i = 0; i < videoStreams.length(); i++) {
                    JSONObject vs = videoStreams.optJSONObject(i);
                    if (vs == null) continue;
                    String url = vs.optString("url", "");
                    String qLabel = vs.optString("quality", "480p");
                    boolean videoOnly = vs.optBoolean("videoOnly", true);
                    if (TextUtils.isEmpty(url)) continue;
                    int h = 480;
                    try { h = Integer.parseInt(qLabel.replaceAll("[^0-9]", "")); } catch (Exception ignored) {}
                    if (!videoOnly) {
                        qualities.add(0, new QualityOption(qLabel + " (Fast)", h, url, null, false));
                        if (bestMuxedUrl == null) bestMuxedUrl = url;
                    } else if (bestAudioUrl != null) {
                        qualities.add(new QualityOption(qLabel, h, url, bestAudioUrl, false));
                    }
                }
            }

            if (!TextUtils.isEmpty(hls)) {
                qualities.add(new QualityOption("Auto (HLS)", 720, hls, null, true));
            }

            if (qualities.isEmpty()) return null;
            VideoItem hist = new VideoItem(
                    videoId, title, channel, avatar, thumb,
                    YouTubeBackend.formatDuration(durSec),
                    durSec, 0L, "", System.currentTimeMillis()
            );
            return new StreamBundle(
                    videoId, title, channel, avatar, desc, durSec,
                    qualities, bestAudioUrl,
                    new ArrayList<SubtitleOption>(),
                    new ArrayList<VideoItem>(),
                    null, "720p", bestMuxedUrl, bestAudioUrl,
                    hist
            );
        }
    }
}
