package com.flavio26.btscanner;

import java.util.Locale;

/** Lógica pura del actualizador (sin Android) para poder probarla en el PC. */
final class UpdateLogic {
    static final String REPO = "flavio26/bt-scanner";
    static final String LATEST_API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    static final String DOWNLOAD_PREFIX = "https://github.com/" + REPO + "/releases/download/";
    private UpdateLogic() {}

    /** "v1.10.2" -> {1,10,2}; ignora sufijos como "-beta". */
    static int[] parse(String v) {
        if (v == null) return new int[] {0, 0, 0};
        v = v.trim();
        if (v.startsWith("v") || v.startsWith("V")) v = v.substring(1);
        int dash = v.indexOf('-'); if (dash >= 0) v = v.substring(0, dash);
        String[] p = v.split("\\.");
        int[] r = new int[3];
        for (int i = 0; i < 3 && i < p.length; i++) {
            try { r[i] = Integer.parseInt(p[i].replaceAll("[^0-9]", "")); } catch (NumberFormatException e) { r[i] = 0; }
        }
        return r;
    }
    /** true si remote es estrictamente más nueva que local. */
    static boolean isNewer(String remote, String local) {
        int[] a = parse(remote), b = parse(local);
        for (int i = 0; i < 3; i++) if (a[i] != b[i]) return a[i] > b[i];
        return false;
    }
    /** Solo se aceptan descargas de las releases de nuestro repositorio por HTTPS. */
    static boolean trustedUrl(String url) { return url != null && url.startsWith(DOWNLOAD_PREFIX) && !url.contains(".."); }
    /** Busca en SHA256SUMS.txt la línea del fichero y devuelve el hash en minúsculas, o null. */
    static String expectedSha(String sums, String fileName) {
        if (sums == null) return null;
        for (String line : sums.split("\\r?\\n")) {
            String[] p = line.trim().split("\\s+");
            if (p.length == 2 && p[1].replace("*", "").equals(fileName) && p[0].matches("[0-9a-fA-F]{64}")) return p[0].toLowerCase(Locale.ROOT);
        }
        return null;
    }
    static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }
    /** Android 12+ (API 31) permite que una app se actualice a sí misma sin la pantalla "Instalar"
     *  si tiene el permiso de instalar apps. Si un intento silencioso ya falló, se vuelve al diálogo. */
    static boolean silentOk(int sdk, boolean canInstall, boolean silentFailed) { return sdk >= 31 && canInstall && !silentFailed; }
    /** ¿Sirve la descarga preparada? Solo si es justo la versión publicada y sigue siendo más nueva que la instalada. */
    static boolean stagedUsable(String stagedVersion, String remoteTag, String local) {
        return stagedVersion != null && isNewer(stagedVersion, local) && !isNewer(remoteTag, stagedVersion) && !isNewer(stagedVersion, remoteTag);
    }
    /** Recorta las notas de la release para el diálogo. */
    static String notes(String body) {
        if (body == null) return "";
        String s = body.replace("\r", "").replaceAll("\\n{3,}", "\n\n").trim();
        return s.length() > 450 ? s.substring(0, 447) + "…" : s;
    }
}
