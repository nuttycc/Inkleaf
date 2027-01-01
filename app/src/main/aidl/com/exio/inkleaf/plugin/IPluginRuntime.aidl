package com.exio.inkleaf.plugin;

import android.os.ParcelFileDescriptor;

// Each binding owns exactly one pair of pipes. No script or RPC payload crosses Binder.
oneway interface IPluginRuntime {
    void connect(in ParcelFileDescriptor input, in ParcelFileDescriptor output);
    void stop();
}
