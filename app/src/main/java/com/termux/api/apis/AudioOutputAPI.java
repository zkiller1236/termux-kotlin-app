package com.termux.api.apis;

import android.content.Context;
import android.content.Intent;
import android.util.JsonWriter;

import com.termux.api.TermuxApiReceiver;
import com.termux.api.util.ResultReturner;
import com.termux.app.audio.AudioRelay;

/**
 * `termux-audio-output`: where audio from PulseAudio plays. Extra `device`: speaker, bluetooth, auto, or absent for
 * status only. This fork's own method; not part of termux/termux-api.
 */
public class AudioOutputAPI {

    public static void onReceive(TermuxApiReceiver apiReceiver, final Context context, Intent intent) {
        final String device = intent.getStringExtra("device");
        final boolean valid = device == null || AudioRelay.setOutput(context, device);
        ResultReturner.returnData(apiReceiver, intent, new ResultReturner.ResultJsonWriter() {
            @Override
            public void writeJson(JsonWriter out) throws Exception {
                out.beginObject();
                if (!valid) out.name("error").value("Unknown device '" + device + "': use speaker, bluetooth or auto");
                out.name("output").value(AudioRelay.getOutput(context));
                out.name("relay_running").value(AudioRelay.isRunning());
                String playing = AudioRelay.currentDeviceName();
                out.name("playing_on").value(playing == null ? "(idle)" : playing);
                out.name("fifo").value(AudioRelay.FIFO_PATH);
                out.endObject();
            }
        });
    }
}
