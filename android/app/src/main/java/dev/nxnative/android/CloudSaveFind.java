package dev.nxnative.android;
// zn51: new file. A game's save for cloud saves (CloudSaveStore.Files): here because Folders, Game and SaveUi are package-private.

import android.content.Context;

public final class CloudSaveFind {
    private CloudSaveFind() {}

    /** The save the game's next start uses (Folders.save) and its backups folder (SaveUi.target); null for a title without a game card */
    public static CloudSaveStore.Files of(Context c, String titleId) {
        for (Game g : Game.load(c)) if (g.titleId.equalsIgnoreCase(titleId)) return new CloudSaveStore.Files(Folders.save(c, g), SaveUi.target(c, g));
        return null;
    }

    /** The name the game card shows */
    public static String name(Context c, String titleId) {
        for (Game g : Game.load(c)) if (g.titleId.equalsIgnoreCase(titleId)) return g.name;
        return titleId;
    }
}
