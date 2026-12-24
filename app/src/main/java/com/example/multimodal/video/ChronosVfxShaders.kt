package com.example.multimodal.video

/**
 * Genre, Anime, 3D Animation & OpenGL VFX shader directives for CHRONOS APEX-V.
 * Provides authentic fragment shader GLSL code, visual style lock anchors, and
 * camera energy profiles for every video style chip.
 */
enum class ChronosGenre(
    val displayLabel: String,
    val styleLockTokens: String,
    val vfxDescription: String,
    val shaderName: String
) {
    AUTO(
        displayLabel = "Auto",
        styleLockTokens = "cinematic cohesive lighting, smooth motion framing, sharp high-definition detail",
        vfxDescription = "Adaptive filmic LUT + subtle atmospheric depth",
        shaderName = "adaptive_filmic_vfx"
    ),
    CINEMATIC_MOVIE(
        displayLabel = "Cinematic",
        styleLockTokens = "35mm theatrical cinema still, teal-and-orange filmic color grade, anamorphic lens flare, shallow depth of field, subtle film grain",
        vfxDescription = "Warm/teal filmic LUT + anamorphic flare + subtle grain",
        shaderName = "cinematic_lut_grain"
    ),
    ANIME_SAKUGA(
        displayLabel = "Anime",
        styleLockTokens = "high-budget Japanese anime feature film frame, crisp cel-shading, dynamic sakuga linework, vibrant painted sky, dramatic rim glow",
        vfxDescription = "Cel contrast boost + dynamic speedlines + impact bloom",
        shaderName = "anime_sakuga_speedlines"
    ),
    THREE_D_ANIMATION(
        displayLabel = "3D Anim",
        styleLockTokens = "Pixar and Unreal Engine 5 stylized 3D animated film render, global illumination, expressive soft studio lighting, crisp subsurface detail",
        vfxDescription = "Vibrancy lift + smooth specular bloom + orbiting camera curve",
        shaderName = "three_d_vibrance_bloom"
    ),
    VFX_ACTION(
        displayLabel = "VFX Action",
        styleLockTokens = "blockbuster sci-fi VFX action frame, volumetric glowing embers and energy sparks, neon reflections, dramatic high-contrast rim light",
        vfxDescription = "Procedural embers/rain/neon glow + energetic vignette pulse",
        shaderName = "vfx_action_particles"
    ),
    DOCUMENTARY(
        displayLabel = "Doc / Reels",
        styleLockTokens = "crisp National Geographic documentary photography, authentic natural daylight, clear editorial framing, realistic micro-textures",
        vfxDescription = "Clean natural balance + crisp clarity + gentle Ken Burns drift",
        shaderName = "documentary_clean_hd"
    )
}

object ChronosVfxShaders {

    /**
     * Generates a valid OpenGL ES fragment shader program matching the requested [ChronosGenre]
     * for use with Media3 `GlEffect` / `BaseGlShaderProgram` compositing passes.
     */
    fun fragmentShaderForGenre(genre: ChronosGenre): String = when (genre) {
        ChronosGenre.ANIME_SAKUGA -> """
            #version 100
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uTimeSec;
            varying vec2 vTexSamplingCoord;
            void main() {
                vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
                vec3 boosted = pow(max(c.rgb, 0.0), vec3(0.92)) * 1.12;
                float radial = length(vTexSamplingCoord - vec2(0.5));
                float streak = smoothstep(0.32, 0.65, radial) * abs(sin(atan(vTexSamplingCoord.y - 0.5, vTexSamplingCoord.x - 0.5) * 42.0 + uTimeSec * 6.0));
                gl_FragColor = vec4(clamp(boosted + vec3(streak * 0.08), 0.0, 1.0), c.a);
            }
        """.trimIndent()

        ChronosGenre.VFX_ACTION -> """
            #version 100
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uTimeSec;
            varying vec2 vTexSamplingCoord;
            void main() {
                vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
                float ember = smoothstep(0.985, 1.0, sin(vTexSamplingCoord.x * 95.0 + uTimeSec * 2.5) * cos(vTexSamplingCoord.y * 70.0 - uTimeSec * 4.2));
                vec3 graded = c.rgb * vec3(1.06, 0.98, 1.08);
                vec3 glow = vec3(1.0, 0.45, 0.12) * ember * 0.65;
                float vig = 1.0 - smoothstep(0.45, 0.85, length(vTexSamplingCoord - vec2(0.5))) * 0.35;
                gl_FragColor = vec4(clamp((graded + glow) * vig, 0.0, 1.0), c.a);
            }
        """.trimIndent()

        ChronosGenre.THREE_D_ANIMATION -> """
            #version 100
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uTimeSec;
            varying vec2 vTexSamplingCoord;
            void main() {
                vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
                float luma = dot(c.rgb, vec3(0.299, 0.587, 0.114));
                vec3 vibrant = mix(vec3(luma), c.rgb, 1.18);
                gl_FragColor = vec4(clamp(vibrant * 1.04, 0.0, 1.0), c.a);
            }
        """.trimIndent()

        ChronosGenre.DOCUMENTARY -> """
            #version 100
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uTimeSec;
            varying vec2 vTexSamplingCoord;
            void main() {
                vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
                vec3 crisp = (c.rgb - 0.5) * 1.05 + 0.5;
                gl_FragColor = vec4(clamp(crisp, 0.0, 1.0), c.a);
            }
        """.trimIndent()

        ChronosGenre.AUTO -> """
            #version 100
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uTimeSec;
            varying vec2 vTexSamplingCoord;
            void main() {
                vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
                vec3 balanced = mix(c.rgb, (c.rgb - 0.5) * 1.04 + 0.5, 0.65);
                float softVig = 1.0 - smoothstep(0.50, 0.90, length(vTexSamplingCoord - vec2(0.5))) * 0.16;
                gl_FragColor = vec4(clamp(balanced * softVig, 0.0, 1.0), c.a);
            }
        """.trimIndent()

        ChronosGenre.CINEMATIC_MOVIE -> """
            #version 100
            precision mediump float;
            uniform sampler2D uTexSampler;
            uniform float uTimeSec;
            varying vec2 vTexSamplingCoord;
            void main() {
                vec4 c = texture2D(uTexSampler, vTexSamplingCoord);
                vec3 tealShadows = mix(vec3(0.92, 0.99, 1.05), vec3(1.06, 1.01, 0.93), dot(c.rgb, vec3(0.299, 0.587, 0.114)));
                float grain = fract(sin(dot(vTexSamplingCoord + uTimeSec * 0.01, vec2(12.9898, 78.233))) * 43758.5453) * 0.025;
                float vig = 1.0 - smoothstep(0.42, 0.85, length(vTexSamplingCoord - vec2(0.5))) * 0.28;
                gl_FragColor = vec4(clamp((c.rgb * tealShadows + grain) * vig, 0.0, 1.0), c.a);
            }
        """.trimIndent()
    }

    /**
     * Auto-detects the closest [ChronosGenre] from English, Bengali, Hindi, Banglish, or Hinglish prompts.
     */
    fun detectGenre(prompt: String, explicitGenre: ChronosGenre = ChronosGenre.AUTO): ChronosGenre {
        if (explicitGenre != ChronosGenre.AUTO) return explicitGenre
        val lower = prompt.trim().lowercase()
        return when {
            listOf("anime", "manga", "sakuga", "ghibli", "naruto", "2d animation", "অ্যানিমে", "এনিমে").any { lower.contains(it) } ->
                ChronosGenre.ANIME_SAKUGA
            listOf("3d", "pixar", "disney", "unreal", "cartoon", "3d animation").any { lower.contains(it) } ->
                ChronosGenre.THREE_D_ANIMATION
            listOf("vfx", "action", "explosion", "cyberpunk", "sci-fi", "laser", "lightning", "fire", "superhero", "fight", "সাই-ফাই").any { lower.contains(it) } ->
                ChronosGenre.VFX_ACTION
            listOf("documentary", "history", "facts", "explainer", "news", "reel", "shorts", "তথ্যচিত্র").any { lower.contains(it) } ->
                ChronosGenre.DOCUMENTARY
            else -> ChronosGenre.CINEMATIC_MOVIE
        }
    }
}
