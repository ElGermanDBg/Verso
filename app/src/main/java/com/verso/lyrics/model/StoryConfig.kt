package com.verso.lyrics.model

import android.net.Uri
import androidx.annotation.FontRes
import com.verso.lyrics.R

/** Estilos visuales disponibles para las letras sobre la foto. */
enum class LyricStyle(val label: String) {
    SCROLL("Scroll"),
    FOCUS("Enfoque"),
    CARD("Tarjeta"),
    HIGHLIGHT("Etiqueta"),
    CINEMA("Cine"),
    STACK("Apilado"),
    POSTER("Póster"),
    SPOT("Golpe"),
    MARKER("Resaltador"),
    SPLIT("Editorial"),
    ECHO("Eco"),
    COLLAGE("Collage"),
    GLASS("Cristal")
}

/** Animaciones de entrada y ritmo para el verso activo. */
enum class LyricAnimation(val label: String) {
    FADE_UP("Deslizar"),
    KARAOKE("Karaoke"),
    POP_BOUNCE("Rebote"),
    WORD_BY_WORD("Palabra"),
    TYPEWRITER("Máquina"),
    GLOW_PULSE("Neón")
}

/** Efectos visuales aplicados al texto del verso activo. */
enum class LyricEffect(val label: String) {
    NONE("Normal"),
    NEON("Neón"),
    OUTLINE("Contorno"),
    GLITCH("Glitch"),
    GRADIENT("Degradado"),
    SHADOW_3D("3D"),
    HOLLOW_OVERLAP("Doble capa"),
    VHS_CHROMA("VHS"),
    NEON_FLICKER("Parpadeo"),
    HOLLOW("Hueco"),
    MIRROR("Reflejo")
}

/** Efectos atmosféricos aplicados sobre la escena completa. */
enum class SceneEffect(val label: String) {
    NONE("Ninguno"),
    FILM_GRAIN("Grano cine"),
    VHS_RETRO("VHS"),
    PARTICLES("Partículas"),
    SNOW("Nieve"),
    BEAT_FLASH("Destello")
}

/** Recorte y orientación normalizados (0..1) aplicados a la foto original. */
data class PhotoCropRect(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 1f,
    val rotationDeg: Int = 0,
    val flipHorizontal: Boolean = false
) {
    val isDefault: Boolean
        get() = left <= 0.001f &&
            top <= 0.001f &&
            right >= 0.999f &&
            bottom >= 0.999f &&
            ((rotationDeg % 360) + 360) % 360 == 0 &&
            !flipHorizontal
}

/** Filtros de color aplicados a la foto de fondo. */
enum class PhotoFilter(val label: String) {
    NONE("Original"),
    WARM("Cálido"),
    COOL("Frío"),
    BW("B&N"),
    VINTAGE("Vintage"),
    MOODY("Nocturno")
}

/** Alineación horizontal del bloque de letras. */
enum class LyricAlignment(val label: String) {
    LEFT("Izquierda"),
    CENTER("Centro"),
    RIGHT("Derecha")
}

/** Pinceles de dibujo libre sobre la foto. */
enum class BrushStyle(val label: String) {
    CHALK("Tiza"),
    NEON("Neón"),
    MARKER("Marcador"),
    ARROW("Flecha")
}

/** Punto normalizado (0..1) dentro del lienzo 9:16. */
data class DrawingPoint(val x: Float, val y: Float)

/** Trazo dibujado sobre la foto con coordenadas normalizadas. */
data class DrawingStroke(
    val points: List<DrawingPoint>,
    val color: Int,
    val widthNorm: Float,
    val style: BrushStyle
)

/** Familias tipográficas embebidas para el bloque de letras. */
enum class LyricFont(val label: String, @FontRes val fontRes: Int) {
    MODERNA("Moderna", R.font.font_moderna),
    EDITORIAL("Editorial", R.font.font_editorial),
    IMPACTO("Impacto", R.font.font_impacto),
    MANUSCRITA("Script", R.font.font_manuscrita),
    NEON("Retro", R.font.font_neon),
    MAQUINA("Máquina", R.font.font_maquina)
}

/** Relación de aspecto soportada para el lienzo y la exportación MP4/PNG. */
enum class StoryAspectRatio(
    val label: String,
    val ratio: Float,
    val widthHigh: Int,
    val heightHigh: Int,
    val widthFast: Int,
    val heightFast: Int
) {
    STORY_9_16("9:16", 9f / 16f, 1080, 1920, 720, 1280),
    FEED_4_5("4:5", 4f / 5f, 1080, 1344, 720, 896),
    SQUARE_1_1("1:1", 1f, 1080, 1080, 720, 720)
}

/** Calidad de exportación de video. */
enum class ExportQuality(val label: String) {
    HIGH("1080p HD"),
    FAST("720p Rápido")
}

/** Estilo visual de la tarjeta de canción sobre el lienzo. */
enum class SongBadgeStyle(val label: String) {
    PILL("Clásica"),
    MINIMAL("Minimal"),
    VINYL("Vinilo")
}

/** Configuración completa de una historia musical editable y exportable a MP4. */
data class StoryConfig(
    val photoUri: Uri? = null,
    val track: LocalTrack? = null,
    val clipStartMs: Long = 0L,
    val clipDurationMs: Long = 15_000L,
    val lyricsOffsetMs: Int = 0,
    val style: LyricStyle = LyricStyle.SCROLL,
    val animation: LyricAnimation = LyricAnimation.FADE_UP,
    val effect: LyricEffect = LyricEffect.NONE,
    val font: LyricFont = LyricFont.MODERNA,
    val photoFilter: PhotoFilter = PhotoFilter.NONE,
    val textAlignment: LyricAlignment = LyricAlignment.CENTER,
    val textColor: Int = 0xFFFFFFFF.toInt(),
    val accentColor: Int = 0xFFFF5C8A.toInt(),
    val backgroundDim: Float = 0.35f,
    val showSongBadge: Boolean = true,
    val lyricPosX: Float = 0.5f,
    val lyricPosY: Float = 0.55f,
    val lyricScale: Float = 1.0f,
    val lyricRotationDeg: Float = 0f,
    val lyricsBehindSubject: Boolean = false,
    val beatPulseEnabled: Boolean = false,
    val strokes: List<DrawingStroke> = emptyList(),
    val aspectRatio: StoryAspectRatio = StoryAspectRatio.STORY_9_16,
    val exportQuality: ExportQuality = ExportQuality.HIGH,
    val songBadgeStyle: SongBadgeStyle = SongBadgeStyle.PILL,
    val showVisualizer: Boolean = false,
    val photoMotionEnabled: Boolean = false,
    val photoScale: Float = 1.0f,
    val photoOffsetX: Float = 0f,
    val photoOffsetY: Float = 0f,
    val sceneEffect: SceneEffect = SceneEffect.NONE,
    val backgroundBlur: Float = 0f,
    val photoCrop: PhotoCropRect = PhotoCropRect(),
    val motionPhotoEnabled: Boolean = true
)
