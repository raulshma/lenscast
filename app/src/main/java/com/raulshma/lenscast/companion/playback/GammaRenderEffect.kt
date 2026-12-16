package com.raulshma.lenscast.companion.playback

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.view.View
import androidx.annotation.RequiresApi
import com.raulshma.lenscast.camera.model.PreviewAdjustPolicy

/**
 * The Android gamma curve (issue #45), as a [RenderEffect] over a video
 * surface: `out = in^(100/γ)` per channel in a RuntimeShader (API 33+).
 * A `ColorMatrix` cannot express the curve — it is affine per channel —
 * which is why this is a shader and not a matrix. Below API 33 there is no
 * RuntimeShader, so gamma is a documented no-op there (the web client's
 * SVG filter has no such floor; this is the platform split, not a product
 * choice).
 *
 * Neutral is the absence of an effect, exactly like the web's
 * `filter: none`: the surface renders untouched and pays nothing. The
 * effect reaches TextureView/ImageView content (drawn by the view system)
 * and never a SurfaceView's own surface — which is why the companion
 * stage's surfaces are TextureViews (see [GammaTextureRenderer]).
 */
object GammaRenderEffect {

    private const val GAMMA_SHADER = """
        uniform shader uContent;
        uniform float uExponent;
        vec4 main(vec2 coord) {
            vec4 c = uContent.eval(coord);
            float e = uExponent;
            return vec4(
                pow(clamp(c.r, 0.0, 1.0), e),
                pow(clamp(c.g, 0.0, 1.0), e),
                pow(clamp(c.b, 0.0, 1.0), e),
                c.a);
        }
    """

    /**
     * Applies [gammaHundredths] to [view]'s rendering: the pow curve away
     * from neutral, no effect at neutral or below API 33. Cheap to call on
     * every recomposition — the views the stage passes keep their EGL/texture
     * plumbing and only the effect object changes with the value.
     */
    fun applyTo(view: View, gammaHundredths: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        view.setRenderEffect(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !PreviewAdjustPolicy.isNeutral(gammaHundredths)
            ) {
                gammaEffect(gammaHundredths)
            } else {
                null
            },
        )
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun gammaEffect(gammaHundredths: Int): RenderEffect {
        val shader = RuntimeShader(GAMMA_SHADER)
        shader.setFloatUniform("uExponent", PreviewAdjustPolicy.gammaExponent(gammaHundredths))
        return RenderEffect.createRuntimeShaderEffect(shader, "uContent")
    }
}
