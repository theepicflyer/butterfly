package io.github.theepicflyer.butterfly.lm

import java.io.File

/**
 * The language model runtime in C (`app/src/main/cpp`, `lm.h`), one handle per open model file.
 * Unit tests load a build for the desktop from the `lm.native` system property (see
 * app/build.gradle.kts); the app loads its own `libbutterflylm.so`.
 */
internal object NativeLm {
    init {
        val path = System.getProperty("lm.native")
        if (path == null) {
            System.loadLibrary("butterflylm")
        } else {
            // A JNI library loads into one class loader per JVM, and Robolectric tests run in
            // their own: each loads a copy.
            val copy = File.createTempFile("butterflylm", ".so").apply { deleteOnExit() }
            File(path).copyTo(copy, overwrite = true)
            System.load(copy.path)
        }
    }

    const val KERNEL_AUTO = 0
    const val KERNEL_PLAIN = 1
    const val KERNEL_DOTPROD = 2

    /** Maps the model file; throws IllegalStateException with the reason if it can't. */
    @JvmStatic external fun open(path: String): Long

    @JvmStatic external fun close(handle: Long)

    @JvmStatic external fun vocab(handle: Long): Int

    @JvmStatic external fun kernel(handle: Long): Int

    /** Forces a kernel (a kernel the CPU lacks isn't taken); returns the one in use. */
    @JvmStatic external fun setKernel(handle: Long, kernel: Int): Int

    /**
     * Runs tokens[0..n) at positions pos.. (pos at most the number of positions the model has
     * kept) and writes the log-probabilities of the next token into [out]. Throws
     * IllegalStateException on bad input.
     */
    @JvmStatic external fun run(handle: Long, tokens: IntArray, n: Int, pos: Int, out: FloatArray)
}
