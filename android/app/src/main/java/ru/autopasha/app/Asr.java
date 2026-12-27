package ru.autopasha.app;

/** Нативная часть распознавания (android/asr/jni.c). Без Android-зависимостей: проверяется и на обычной Java. */
final class Asr {
    private Asr() {}

    static final boolean LOADED = loadLibrary();

    private static boolean loadLibrary() {
        try {
            System.loadLibrary("apasr");
            return true;
        } catch (Throwable t) {
            return false; // процессор без нашей сборки (x86): запись идёт как раньше, без текста
        }
    }

    static native long load(String asrPath, String vadPath, int threads);

    static native long open(long models, String lang);

    /** События tinyasr — JSON-массив в UTF-8. */
    static native byte[] push(long session, float[] pcm, int n);

    static native void close(long session);
}
