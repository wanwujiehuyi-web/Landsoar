package com.skydive.mobile.ui

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure C-infinity continuous analytical AGSL liquid-glass orb shader (Android 13+ / API 33+).
 * Uses ZERO lattice/floor/fract grid noise — purely continuous trigonometric domain-warped
 * aurora ribbons + 3D spherical refraction + orbiting Gaussian metaballs + Fresnel glass rim,
 * guaranteeing silky artifact-free rendering on Snapdragon Adreno, Mali, and PowerVR GPUs.
 * Always outputs premultiplied alpha `half4(col * alpha, alpha)`.
 */
private const val LANDSOAR_ORB_AGSL = """
uniform float2 iResolution;
uniform float iTime;
uniform float iAudio;
uniform float iListen;
uniform float iExec;

half4 main(float2 fragCoord) {
    float minDim = max(min(iResolution.x, iResolution.y), 1.0);
    float2 uv = (fragCoord - 0.5 * iResolution) / minDim;

    float dist = length(uv);
    float angle = atan(uv.y, uv.x);

    float flowSpeed = mix(0.55, 1.05, iListen);
    flowSpeed = mix(flowSpeed, 1.55, iExec);
    float t = iTime * flowSpeed;

    // Gentle breathing + organic sound-reactive radial edge ripples
    float breathe = sin(iTime * 1.5) * 0.008;
    float audioWave = (sin(angle * 5.0 + iTime * 3.1) * 0.62 +
                       cos(angle * 3.0 - iTime * 2.3) * 0.38) * 0.024 * iAudio * iListen;
    float execWave = sin(angle * 4.0 - iTime * 3.6) * 0.011 * iExec;
    float radius = 0.305 + breathe + iAudio * iListen * 0.028 + audioWave + execWave;

    float rNorm = clamp(dist / max(radius, 0.001), 0.0, 1.0);
    float z = sqrt(max(0.0, 1.0 - rNorm * rNorm));

    // Normalized sphere coordinates with subtle 3D spherical glass refraction
    float2 sp = uv / max(radius, 0.001);
    float2 w = sp * (1.28 - 0.38 * z);

    // Continuous C-infinity domain-warped fluid harmonics (zero grid seams on mobile GPUs)
    float2 q = float2(
        sin(w.y * 2.25 + t * 0.92) + 0.52 * cos(w.x * 3.05 - t * 0.68),
        cos(w.x * 2.45 - t * 0.84) + 0.52 * sin(w.y * 2.85 + t * 0.61)
    );
    float2 w2 = w + 0.44 * q;
    float flowA = 0.5 + 0.5 * sin(w2.x * 2.35 + w2.y * 1.85 + t * 0.78);
    float flowB = 0.5 + 0.5 * cos(w2.x * 1.65 - w2.y * 2.75 - t * 0.96 + flowA * 1.65);
    float ribbon = pow(clamp(0.5 + 0.5 * sin((w2.x * 2.05 - w2.y * 2.55) + q.x * 1.35 - t * 1.05), 0.0, 1.0), 2.0);

    // Three silky orbiting internal aurora metaballs (pure smooth Gaussian falloff)
    float2 c1 = float2(cos(t * 0.74), sin(t * 0.58)) * 0.36;
    float2 c2 = float2(cos(-t * 0.61 + 2.15), sin(-t * 0.79 + 2.15)) * 0.42;
    float2 c3 = float2(sin(t * 0.88 + 4.18), cos(t * 0.52 + 4.18)) * 0.30;
    float b1 = exp(-dot(sp - c1, sp - c1) * 3.1);
    float b2 = exp(-dot(sp - c2, sp - c2) * 2.7);
    float b3 = exp(-dot(sp - c3, sp - c3) * 3.9);

    // Idle palette: deep twilight indigo -> aurora blue -> amethyst violet -> soft sky highlight
    float3 idleDeep = float3(0.068, 0.078, 0.215);
    float3 idleBlue = float3(0.376, 0.647, 0.980);
    float3 idleViolet = float3(0.655, 0.545, 0.980);
    float3 idleSky = float3(0.220, 0.741, 0.973);
    float3 idleCol = mix(idleDeep, idleBlue, clamp(flowA * 0.65 + b1 * 0.55, 0.0, 1.0));
    idleCol = mix(idleCol, idleViolet, clamp(flowB * 0.55 + b2 * 0.50, 0.0, 1.0));
    idleCol += idleSky * (ribbon * 0.36 + b3 * 0.34);

    // Listening palette: deep teal -> luminous sky -> mint emerald -> bright ice-white core
    float3 listenDeep = float3(0.038, 0.165, 0.245);
    float3 listenSky = float3(0.220, 0.741, 0.973);
    float3 listenMint = float3(0.204, 0.827, 0.600);
    float3 listenCore = float3(0.920, 0.990, 1.000);
    float3 listenCol = mix(listenDeep, listenSky, clamp(flowA * 0.60 + b1 * 0.60, 0.0, 1.0));
    listenCol = mix(listenCol, listenMint, clamp(flowB * 0.55 + b2 * 0.58, 0.0, 1.0));
    listenCol += listenCore * ((1.0 - smoothstep(0.0, 0.76, rNorm)) * (0.24 + 0.34 * iAudio) + ribbon * 0.24);

    // Executing / Thinking palette: royal indigo -> vivid aurora violet -> electric sky ribbons
    float3 execDeep = float3(0.135, 0.095, 0.340);
    float3 execViolet = float3(0.655, 0.545, 0.980);
    float3 execSky = float3(0.220, 0.741, 0.973);
    float3 execCol = mix(execDeep, execViolet, clamp(flowA * 0.65 + b1 * 0.58, 0.0, 1.0));
    execCol = mix(execCol, execSky, clamp(flowB * 0.55 + b2 * 0.55, 0.0, 1.0));
    execCol += float3(0.86, 0.92, 1.0) * (ribbon * 0.42 + b3 * 0.28);

    float3 orbCol = mix(idleCol, listenCol, iListen);
    orbCol = mix(orbCol, execCol, iExec * (1.0 - iListen * 0.5));

    // Smooth 3D spherical lighting: soft depth vignette + Fresnel glass rim + dual catchlights
    orbCol *= (0.76 + 0.32 * z);
    float fresnel = pow(1.0 - z, 2.5);
    float3 rimTint = mix(float3(0.62, 0.84, 1.0), float3(0.45, 0.98, 0.84), iListen);
    rimTint = mix(rimTint, float3(0.85, 0.76, 1.0), iExec * 0.72);
    orbCol += rimTint * fresnel * (0.68 + 0.35 * iAudio * iListen);

    // Top-left liquid glass specular catchlight + gentle bottom-right caustic bounce
    float2 specPos = sp - float2(-0.32, -0.34);
    float spec = exp(-dot(specPos, specPos) * 7.5) * 0.44;
    float2 causticPos = sp - float2(0.36, 0.38);
    float caustic = exp(-dot(causticPos, causticPos) * 5.2) * 0.20;
    orbCol += float3(0.96, 0.99, 1.0) * spec + rimTint * caustic;

    // Anti-aliased sphere mask
    float sphereMask = 1.0 - smoothstep(radius - 0.007, radius + 0.011, dist);

    // Silky ambient outer halo fading cleanly to zero before canvas edges
    float outerDist = max(dist - radius, 0.0);
    float haloStrength = 0.34 + 0.22 * iListen + 0.26 * iAudio * iListen + 0.18 * iExec;
    float halo = exp(-outerDist * outerDist * 130.0) * haloStrength;
    float edgeFade = 1.0 - smoothstep(0.38, 0.495, dist);
    halo *= edgeFade;

    float3 haloCol = mix(float3(0.376, 0.647, 0.980), float3(0.204, 0.827, 0.600), iListen);
    haloCol = mix(haloCol, float3(0.655, 0.545, 0.980), 0.32 + 0.45 * iExec);

    float alpha = clamp(sphereMask + halo * (1.0 - sphereMask), 0.0, 1.0);
    float3 finalCol = orbCol * sphereMask + haloCol * halo * (1.0 - sphereMask);
    finalCol = clamp(finalCol, 0.0, 1.0);

    return half4(finalCol * alpha, alpha);
}
"""

/**
 * Centerpiece luminous organic fluid voice orb.
 * Uses GPU-accelerated continuous analytical AGSL [RuntimeShader] on Android 13+ (API 33+)
 * with a silky multi-layer radial Canvas fallback on Android 11–12 (API 30–32).
 */
@Composable
fun VoiceOrbCanvas(
    isListening: Boolean,
    isExecuting: Boolean,
    audioLevel: Float,
    modifier: Modifier = Modifier
) {
    val smoothedAudio by animateFloatAsState(
        targetValue = if (isListening) audioLevel.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 90, easing = FastOutSlowInEasing),
        label = "orbAudio"
    )
    val listenMix by animateFloatAsState(
        targetValue = if (isListening) 1f else 0f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "orbListen"
    )
    val execMix by animateFloatAsState(
        targetValue = if (isExecuting) 1f else 0f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "orbExec"
    )

    val timeState = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var startNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                if (startNanos == 0L) startNanos = frameNanos
                timeState.floatValue = ((frameNanos - startNanos) / 1_000_000_000f) % 3600f
            }
        }
    }

    val runtimeShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { RuntimeShader(LANDSOAR_ORB_AGSL) }.getOrNull()
        } else {
            null
        }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val t = timeState.floatValue
            if (runtimeShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runtimeShader.setFloatUniform("iResolution", size.width, size.height)
                runtimeShader.setFloatUniform("iTime", t)
                runtimeShader.setFloatUniform("iAudio", smoothedAudio)
                runtimeShader.setFloatUniform("iListen", listenMix)
                runtimeShader.setFloatUniform("iExec", execMix)
                drawRect(brush = ShaderBrush(runtimeShader))
            } else {
                drawFallbackFluidOrb(
                    time = t,
                    audio = smoothedAudio,
                    listenMix = listenMix,
                    execMix = execMix
                )
            }
        }

        val glyph = when {
            isListening -> Icons.Rounded.GraphicEq
            isExecuting -> Icons.Rounded.AutoAwesome
            else -> Icons.Rounded.Mic
        }
        Icon(
            imageVector = glyph,
            contentDescription = null,
            tint = Color.White.copy(alpha = if (isListening || isExecuting) 0.94f else 0.84f),
            modifier = Modifier.size(34.dp)
        )
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFallbackFluidOrb(
    time: Float,
    audio: Float,
    listenMix: Float,
    execMix: Float
) {
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val minDim = min(size.width, size.height)
    val breathe = sin(time * 1.6f) * minDim * 0.009f
    val radius = minDim * (0.305f + audio * listenMix * 0.03f) + breathe

    val primaryGlow = when {
        listenMix > 0.5f -> SkydiveColors.Emerald
        execMix > 0.5f -> SkydiveColors.AuroraViolet
        else -> SkydiveColors.AuroraBlue
    }
    val secondaryGlow = when {
        listenMix > 0.5f -> SkydiveColors.AuroraSky
        execMix > 0.5f -> SkydiveColors.AuroraSky
        else -> SkydiveColors.AuroraViolet
    }

    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                primaryGlow.copy(alpha = 0.34f + audio * 0.22f),
                secondaryGlow.copy(alpha = 0.14f),
                Color.Transparent
            ),
            center = Offset(cx, cy),
            radius = minDim * 0.49f
        ),
        radius = minDim * 0.49f,
        center = Offset(cx, cy)
    )

    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(
                primaryGlow.copy(alpha = 0.88f),
                SkydiveColors.AuroraDeep.copy(alpha = 0.92f),
                Color(0xFF141236)
            ),
            center = Offset(cx - radius * 0.18f, cy - radius * 0.18f),
            radius = radius * 1.25f
        ),
        radius = radius,
        center = Offset(cx, cy)
    )

    val speed = 0.65f + listenMix * 0.55f + execMix * 0.85f
    for (i in 0 until 3) {
        val phase = time * speed + i * (2f * PI.toFloat() / 3f)
        val bx = cx + cos(phase) * radius * 0.28f
        val by = cy + sin(phase * 1.2f) * radius * 0.24f
        val blobColor = when (i) {
            0 -> primaryGlow
            1 -> secondaryGlow
            else -> SkydiveColors.AuroraSky
        }
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(blobColor.copy(alpha = 0.55f), Color.Transparent),
                center = Offset(bx, by),
                radius = radius * 0.78f
            ),
            radius = radius * 0.78f,
            center = Offset(bx, by)
        )
    }

    drawCircle(
        brush = Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.48f),
                primaryGlow.copy(alpha = 0.35f),
                secondaryGlow.copy(alpha = 0.42f)
            )
        ),
        radius = radius,
        center = Offset(cx, cy),
        style = Stroke(width = 1.6.dp.toPx())
    )
}
