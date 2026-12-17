package dev.sifi11.rfb

/** Packed 0xFFRRGGBB pixels, row-major. Only mutated by the client while holding [RfbClient.lock]. */
class Framebuffer(val width: Int, val height: Int) {
    val pixels = IntArray(width * height)
}
