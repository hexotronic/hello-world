package com.hexotronic.fluxplayer.render

/**
 * GLSL-Shader der Render-Pipeline.
 *
 * Pipeline je neuem Videobild:
 *  1. OES-Kopie: SurfaceTexture -> RGBA-Textur mit Mipmaps (Ringpuffer)
 *  2. Grobe Bewegungsschätzung (volle Block-Suche auf kleiner Mipmap-Stufe, Subpixel)
 *  3. Zwei Verfeinerungsstufen mit Kandidatensuche (räumliche + zeitliche Vorhersage)
 *  4. 3x3-Median-Filter auf dem Bewegungsfeld
 *
 * Pro Bildschirm-Refresh:
 *  5. Anzeige: Zwischenbild zum exakten Zeitpunkt t zwischen Bild A und B,
 *     bewegungskompensiert (Warping beider Bilder entlang des Flusses), inkl. Zoom/Pan
 *     und Bildeinstellungen.
 *
 * Das Bewegungsfeld F ist auf dem Raster von Bild B definiert: A(x + F(x)) ≈ B(x).
 * Es wird mit 16 Bit Genauigkeit in RGBA8 gepackt (x: RG, y: BA).
 */
internal object Shaders {

    // ---------------------------------------------------------------- ES 1.00: OES-Kopie
    val VS_COPY = """
        attribute vec2 aPos;
        varying vec2 vUv;
        void main() {
            gl_Position = vec4(aPos, 0.0, 1.0);
            vUv = aPos * 0.5 + 0.5;
        }
    """.trimIndent()

    /**
     * Kopie aus der SurfaceTexture (bei Verkleinerung 4 Abtastpunkte). Gelesen wird nie über den sichtbaren
     * Bereich hinaus: MediaTek-Decoder füllen den Rand bis zur Speicher-Ausrichtung mit Nullen (= grün in YUV),
     * die Transformationsmatrix der SurfaceTexture schützt nur bei Abtastung innerhalb von 0..1.
     */
    val FS_COPY_OES = """
        #extension GL_OES_EGL_image_external : require
        #ifdef GL_FRAGMENT_PRECISION_HIGH
        precision highp float;
        #else
        precision mediump float;
        #endif
        uniform samplerExternalOES uTex;
        uniform mat4 uTexMatrix;
        uniform vec2 uOff;
        varying vec2 vUv;
        vec4 tap(vec2 o) {
            vec2 uv = clamp(vUv + o, 0.0, 1.0);
            return texture2D(uTex, (uTexMatrix * vec4(uv, 0.0, 1.0)).xy);
        }
        void main() {
            vec4 c = tap(vec2(-uOff.x, -uOff.y)) + tap(vec2(uOff.x, -uOff.y)) +
                tap(vec2(-uOff.x, uOff.y)) + tap(vec2(uOff.x, uOff.y));
            gl_FragColor = vec4(c.rgb * 0.25, 1.0);
        }
    """.trimIndent()

    /**
     * Direktanzeige: Decoder-Bild ohne Zwischenpuffer auf den Bildschirm (mit Zoom/Position über uRect und
     * Bildeinstellungen). Für schwache Grafikchips, deren Treiber die volle Aufbereitung nicht sauber schaffen.
     */
    val FS_DIRECT_OES = """
        #extension GL_OES_EGL_image_external : require
        #ifdef GL_FRAGMENT_PRECISION_HIGH
        precision highp float;
        #else
        precision mediump float;
        #endif
        uniform samplerExternalOES uTex;
        uniform mat4 uTexMatrix;
        uniform vec4 uRect;
        uniform vec4 uAdj;
        uniform int uAdjOn;
        void main() {
            vec2 vuv = (gl_FragCoord.xy - uRect.xy) / uRect.zw;
            if (vuv.x < 0.0 || vuv.y < 0.0 || vuv.x > 1.0 || vuv.y > 1.0) {
                gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }
            vec3 c = texture2D(uTex, (uTexMatrix * vec4(vuv, 0.0, 1.0)).xy).rgb;
            if (uAdjOn == 1) {
                c = (c - 0.5) * uAdj.y + 0.5 + uAdj.x;
                float l = dot(c, vec3(0.299, 0.587, 0.114));
                c = mix(vec3(l), c, uAdj.z);
                c = pow(clamp(c, 0.0, 1.0), vec3(1.0 / uAdj.w));
            }
            gl_FragColor = vec4(clamp(c, 0.0, 1.0), 1.0);
        }
    """.trimIndent()

    // ---------------------------------------------------------------- ES 3.00
    val VS_ES3 = """
        #version 300 es
        in vec2 aPos;
        void main() {
            gl_Position = vec4(aPos, 0.0, 1.0);
        }
    """.trimIndent()

    private val HEADER = """
        #version 300 es
        precision highp float;
        precision highp int;
        precision highp sampler2D;
    """.trimIndent()

    private val COMMON = """
        const float FLOW_RANGE = 0.5;
        vec4 packFlow(vec2 f) {
            vec2 u = clamp(f / (2.0 * FLOW_RANGE) + 0.5, 0.0, 1.0);
            vec2 s = u * 255.0;
            vec2 hi = floor(s);
            vec2 lo = s - hi;
            // +0.25: auch GPUs, die beim Speichern abschneiden statt runden (Mali), behalten den oberen Wert
            return vec4((hi.x + 0.25) / 255.0, lo.x, (hi.y + 0.25) / 255.0, lo.y);
        }
        vec2 unpackFlow(vec4 p) {
            vec2 u = vec2(p.x + p.y / 255.0, p.z + p.w / 255.0);
            return (u - 0.5) * (2.0 * FLOW_RANGE);
        }
        float lumaOf(vec3 c) {
            return dot(c, vec3(0.299, 0.587, 0.114));
        }
    """.trimIndent()

    private fun es3(defines: String, body: String): String =
        HEADER + "\n" + defines + "\n" + COMMON + "\n" + body.trimIndent() + "\n"

    /**
     * Grobe Suche: volle Suche ±R Texel auf Mipmap-Stufe uLod mit 3x3-Block
     * und Subpixel-Verfeinerung (Parabelanpassung).
     */
    fun coarseFs(radius: Int, lambda: Float): String = es3(
        "#define SEARCH_R $radius\n#define LAMBDA ${glFloat(lambda)}",
        """
        uniform sampler2D uPrev;
        uniform sampler2D uCurr;
        uniform int uLod;
        out vec4 fragColor;

        ivec2 gSz;
        ivec2 gP;
        float gB[9];

        float fetchL(sampler2D s, ivec2 p) {
            return lumaOf(texelFetch(s, clamp(p, ivec2(0), gSz - ivec2(1)), uLod).rgb);
        }

        float cost(ivec2 d) {
            float c = 0.0;
            for (int i = 0; i < 9; i++) {
                c += abs(gB[i] - fetchL(uPrev, gP + d + ivec2(i % 3 - 1, i / 3 - 1)));
            }
            return c;
        }

        void main() {
            gSz = textureSize(uCurr, uLod);
            gP = ivec2(gl_FragCoord.xy);
            for (int i = 0; i < 9; i++) {
                gB[i] = fetchL(uCurr, gP + ivec2(i % 3 - 1, i / 3 - 1));
            }
            float best = 1e9;
            ivec2 bestD = ivec2(0);
            for (int dy = -SEARCH_R; dy <= SEARCH_R; dy++) {
                for (int dx = -SEARCH_R; dx <= SEARCH_R; dx++) {
                    ivec2 d = ivec2(dx, dy);
                    float c = cost(d) + LAMBDA * length(vec2(d));
                    if (c < best) {
                        best = c;
                        bestD = d;
                    }
                }
            }
            float c0 = cost(bestD);
            float cxm = cost(bestD - ivec2(1, 0));
            float cxp = cost(bestD + ivec2(1, 0));
            float cym = cost(bestD - ivec2(0, 1));
            float cyp = cost(bestD + ivec2(0, 1));
            vec2 sub = vec2(0.0);
            float ddx = cxm - 2.0 * c0 + cxp;
            float ddy = cym - 2.0 * c0 + cyp;
            if (ddx > 1e-4) sub.x = clamp(0.5 * (cxm - cxp) / ddx, -0.5, 0.5);
            if (ddy > 1e-4) sub.y = clamp(0.5 * (cym - cyp) / ddy, -0.5, 0.5);
            fragColor = packFlow((vec2(bestD) + sub) / vec2(gSz));
        }
        """
    )

    /**
     * Verfeinerung auf einer feineren Pyramidenstufe (Kandidatensuche wie bei 3D-Recursive-Search):
     * Kandidaten = Vorhersage der gröberen Stufe an dieser Stelle und bei den 4 Nachbarn,
     * Nullvektor und zeitliche Vorhersage (Fluss des vorherigen Bildpaars).
     * Um jeden Kandidaten wird ±R gesucht, danach Subpixel-Verfeinerung.
     */
    fun refineFs(radius: Int, lambda: Float, zeroBonus: Float): String = es3(
        "#define SEARCH_R $radius\n#define LAMBDA ${glFloat(lambda)}\n#define ZERO_BONUS ${glFloat(zeroBonus)}\n#define PATCH_STEP 2",
        """
        uniform sampler2D uPrev;
        uniform sampler2D uCurr;
        uniform sampler2D uPred;
        uniform sampler2D uTemporal;
        uniform int uLod;
        uniform int uUseTemporal;
        out vec4 fragColor;

        ivec2 gSz;
        ivec2 gP;
        float gB[9];
        float gBest;
        ivec2 gBestD;

        float fetchL(sampler2D s, ivec2 p) {
            return lumaOf(texelFetch(s, clamp(p, ivec2(0), gSz - ivec2(1)), uLod).rgb);
        }

        ivec2 offs(int i) {
            return ivec2(i % 3 - 1, i / 3 - 1) * PATCH_STEP;
        }

        float cost(ivec2 d) {
            float c = 0.0;
            for (int i = 0; i < 9; i++) {
                c += abs(gB[i] - fetchL(uPrev, gP + d + offs(i)));
            }
            return c;
        }

        vec2 flowAtTexel(sampler2D s, vec2 uv, ivec2 offset) {
            ivec2 sz = textureSize(s, 0);
            ivec2 t = clamp(ivec2(uv * vec2(sz)) + offset, ivec2(0), sz - ivec2(1));
            return unpackFlow(texelFetch(s, t, 0));
        }

        void tryCandidate(vec2 flowUv, float bias) {
            ivec2 c = ivec2(floor(flowUv * vec2(gSz) + 0.5));
            for (int dy = -SEARCH_R; dy <= SEARCH_R; dy++) {
                for (int dx = -SEARCH_R; dx <= SEARCH_R; dx++) {
                    ivec2 d = c + ivec2(dx, dy);
                    float v = cost(d) + bias + LAMBDA * length(vec2(float(dx), float(dy)));
                    if (v < gBest) {
                        gBest = v;
                        gBestD = d;
                    }
                }
            }
        }

        void main() {
            gSz = textureSize(uCurr, uLod);
            gP = ivec2(gl_FragCoord.xy);
            for (int i = 0; i < 9; i++) {
                gB[i] = fetchL(uCurr, gP + offs(i));
            }
            vec2 uv = (vec2(gP) + 0.5) / vec2(gSz);

            gBest = cost(ivec2(0)) - ZERO_BONUS;
            gBestD = ivec2(0);
            tryCandidate(flowAtTexel(uPred, uv, ivec2(0, 0)), 0.0);
            tryCandidate(flowAtTexel(uPred, uv, ivec2(-1, 0)), LAMBDA);
            tryCandidate(flowAtTexel(uPred, uv, ivec2(1, 0)), LAMBDA);
            tryCandidate(flowAtTexel(uPred, uv, ivec2(0, -1)), LAMBDA);
            tryCandidate(flowAtTexel(uPred, uv, ivec2(0, 1)), LAMBDA);
            // Umgebung des Nullvektors: verhindert Einrasten auf Wiederholungen (Gitter, Muster) bei grober Vorhersage
            tryCandidate(vec2(0.0), 0.03);
            if (uUseTemporal == 1) {
                tryCandidate(flowAtTexel(uTemporal, uv, ivec2(0, 0)), LAMBDA * 0.5);
            }

            ivec2 bd = gBestD;
            float c0 = cost(bd);
            float cxm = cost(bd - ivec2(1, 0));
            float cxp = cost(bd + ivec2(1, 0));
            float cym = cost(bd - ivec2(0, 1));
            float cyp = cost(bd + ivec2(0, 1));
            vec2 sub = vec2(0.0);
            float ddx = cxm - 2.0 * c0 + cxp;
            float ddy = cym - 2.0 * c0 + cyp;
            if (ddx > 1e-4) sub.x = clamp(0.5 * (cxm - cxp) / ddx, -0.5, 0.5);
            if (ddy > 1e-4) sub.y = clamp(0.5 * (cym - cyp) / ddy, -0.5, 0.5);
            fragColor = packFlow((vec2(bd) + sub) / vec2(gSz));
        }
        """
    )

    /**
     * Kanten-Verfeinerung (nur „Ultra“): kleine 3x3-Blöcke mit Farbvergleich (RGB) statt Helligkeit,
     * Kandidaten = eigener Vektor, 8 direkte und 4 entfernte Nachbarn, Nullvektor.
     * Dadurch übernehmen Pixel am Objektrand den Vektor der richtigen Seite statt eines Mischvektors.
     */
    fun boundaryFs(lambda: Float): String = es3(
        "#define LAMBDA ${glFloat(lambda)}",
        """
        uniform sampler2D uPrev;
        uniform sampler2D uCurr;
        uniform sampler2D uPred;
        uniform int uLod;
        out vec4 fragColor;

        ivec2 gSz;
        ivec2 gP;
        vec3 gB[9];
        float gBest;
        ivec2 gBestD;

        vec3 fetchC(sampler2D s, ivec2 p) {
            return texelFetch(s, clamp(p, ivec2(0), gSz - ivec2(1)), uLod).rgb;
        }

        float cost(ivec2 d) {
            float c = 0.0;
            for (int i = 0; i < 9; i++) {
                vec3 e = abs(gB[i] - fetchC(uPrev, gP + d + ivec2(i % 3 - 1, i / 3 - 1)));
                c += e.r + e.g + e.b;
            }
            return c;
        }

        void tryVec(vec2 flowUv, float bias) {
            ivec2 d = ivec2(floor(flowUv * vec2(gSz) + 0.5));
            float v = cost(d) + bias;
            if (v < gBest) {
                gBest = v;
                gBestD = d;
            }
        }

        vec2 predAt(ivec2 o) {
            ivec2 sz = textureSize(uPred, 0);
            return unpackFlow(texelFetch(uPred, clamp(gP + o, ivec2(0), sz - ivec2(1)), 0));
        }

        void main() {
            gSz = textureSize(uCurr, uLod);
            gP = ivec2(gl_FragCoord.xy);
            for (int i = 0; i < 9; i++) {
                gB[i] = fetchC(uCurr, gP + ivec2(i % 3 - 1, i / 3 - 1));
            }
            vec2 own = predAt(ivec2(0));
            gBest = 1e9;
            gBestD = ivec2(0);
            tryVec(own, 0.0);
            for (int i = 0; i < 9; i++) {
                if (i == 4) continue;
                tryVec(predAt(ivec2(i % 3 - 1, i / 3 - 1)), LAMBDA);
            }
            tryVec(predAt(ivec2(-3, 0)), LAMBDA * 2.0);
            tryVec(predAt(ivec2(3, 0)), LAMBDA * 2.0);
            tryVec(predAt(ivec2(0, -3)), LAMBDA * 2.0);
            tryVec(predAt(ivec2(0, 3)), LAMBDA * 2.0);
            tryVec(vec2(0.0), LAMBDA * 2.0);

            ivec2 bd = gBestD;
            // Hat sich der Vektor nicht geändert, die Subpixel-Genauigkeit der Vorstufe behalten
            if (bd == ivec2(floor(own * vec2(gSz) + 0.5))) {
                fragColor = packFlow(own);
                return;
            }
            float c0 = cost(bd);
            float cxm = cost(bd - ivec2(1, 0));
            float cxp = cost(bd + ivec2(1, 0));
            float cym = cost(bd - ivec2(0, 1));
            float cyp = cost(bd + ivec2(0, 1));
            vec2 sub = vec2(0.0);
            float ddx = cxm - 2.0 * c0 + cxp;
            float ddy = cym - 2.0 * c0 + cyp;
            if (ddx > 1e-4) sub.x = clamp(0.5 * (cxm - cxp) / ddx, -0.5, 0.5);
            if (ddy > 1e-4) sub.y = clamp(0.5 * (cym - cyp) / ddy, -0.5, 0.5);
            fragColor = packFlow((vec2(bd) + sub) / vec2(gSz));
        }
        """
    )

    /**
     * Szenenwechsel-Erkennung (je Bildpaar): auf einer kleinen Mipmap-Stufe wird jedes Texel von A mit dem
     * ähnlichsten Texel aus der 3x3-Nachbarschaft in B verglichen (Kameraschwenks zählen damit nicht als Schnitt).
     * Der Mittelwert über das Bild ergibt sich danach per Mipmap.
     */
    val CUT_FS: String = es3(
        "",
        """
        uniform sampler2D uA;
        uniform sampler2D uB;
        uniform int uLod;
        out vec4 fragColor;

        void main() {
            ivec2 sz = textureSize(uA, uLod);
            ivec2 p = ivec2(gl_FragCoord.xy);
            vec3 a = texelFetch(uA, p, uLod).rgb;
            float best = 1e9;
            for (int i = 0; i < 9; i++) {
                ivec2 q = clamp(p + ivec2(i % 3 - 1, i / 3 - 1), ivec2(0), sz - ivec2(1));
                vec3 d = abs(a - texelFetch(uB, q, uLod).rgb);
                best = min(best, d.r + d.g + d.b);
            }
            fragColor = vec4(clamp(best * 1.5, 0.0, 1.0), 0.0, 0.0, 1.0);
        }
        """
    )

    /**
     * Güte eines Bewegungsfelds: verschiebt A und B um je die halbe Bewegung zur Bildmitte und vergleicht sie
     * (auf der groben Stufe uLod). 1 = passt nicht. Der Mittelwert (oberste Mipmap) zeigt, ob die Schätzung im großen
     * Teil des Bildes gescheitert ist (sehr schnelle Kameradrehung, Bewegungsunschärfe) – dann zeigt die Anzeige
     * lieber das Originalbild als ein verschmiertes Zwischenbild.
     */
    val CONF_FS: String = es3(
        "",
        """
        uniform sampler2D uA;
        uniform sampler2D uB;
        uniform sampler2D uFlow;
        uniform int uLod;
        out vec4 fragColor;

        void main() {
            vec2 sz = vec2(textureSize(uA, uLod));
            vec2 uv = gl_FragCoord.xy / sz;
            ivec2 fsz = textureSize(uFlow, 0);
            vec2 f = unpackFlow(texelFetch(uFlow, clamp(ivec2(uv * vec2(fsz)), ivec2(0), fsz - ivec2(1)), 0));
            float lod = float(uLod);
            vec3 ca = textureLod(uA, uv + 0.5 * f, lod).rgb;
            vec3 cb = textureLod(uB, uv - 0.5 * f, lod).rgb;
            vec3 d = abs(ca - cb);
            fragColor = vec4(smoothstep(0.08, 0.25, max(max(d.r, d.g), d.b)), 0.0, 0.0, 1.0);
        }
        """
    )

    /**
     * Zeilensprung-Erkennung, Schritt 1: je zwei Zeilen ein Wert (Textur srcW × srcH/2). 1 = über vier Zeilen
     * abwechselnd hell/dunkel mit deutlichem Sprung – der typische Kamm, wenn zwei Halbbilder verschiedener Zeitpunkte
     * ineinander verschachtelt sind. Gezählt wird nur, was sich gegenüber dem vorigen Bild bewegt hat (Kämme
     * entstehen nur durch Bewegung; feststehende feine Muster wie kleine Schrift lösen so keinen Fehlalarm aus).
     * Der Mittelwert (oberste Mipmap) ist der Anteil gekämmter Stellen im Bild.
     */
    val COMB_FS: String = es3(
        "",
        """
        uniform sampler2D uCur;
        uniform sampler2D uPrev;
        uniform int uPrevOn;
        out vec4 fragColor;

        float row(int x, int y, ivec2 lim) {
            return lumaOf(texelFetch(uCur, ivec2(x, clamp(y, 0, lim.y)), 0).rgb);
        }

        float prevRow(int x, int y, ivec2 lim) {
            return lumaOf(texelFetch(uPrev, ivec2(x, clamp(y, 0, lim.y)), 0).rgb);
        }

        void main() {
            ivec2 lim = textureSize(uCur, 0) - ivec2(1);
            ivec2 q = ivec2(gl_FragCoord.xy);
            int x = min(q.x, lim.x);
            int y = q.y * 2;
            float a = row(x, y - 1, lim);
            float b = row(x, y, lim);
            float c = row(x, y + 1, lim);
            float d = row(x, y + 2, lim);
            float d1 = b - a;
            float d2 = c - b;
            float d3 = d - c;
            float m = (d1 * d2 < 0.0 && d2 * d3 < 0.0) ? min(min(abs(d1), abs(d2)), abs(d3)) : 0.0;
            float comb = smoothstep(0.04, 0.10, m);
            if (uPrevOn == 1 && comb > 0.0) {
                float mv = max(max(abs(b - prevRow(x, y, lim)), abs(c - prevRow(x, y + 1, lim))),
                    max(abs(a - prevRow(x, y - 1, lim)), abs(d - prevRow(x, y + 2, lim))));
                comb *= smoothstep(0.02, 0.05, mv);
            }
            fragColor = vec4(comb, 0.0, 0.0, 1.0);
        }
        """
    )

    /**
     * Zeilensprung-Erkennung, Schritt 2 (1×1): Zustand 0..1 mit Nachlauf. Ein Bild mit deutlich vielen Kämmen schaltet
     * sofort ein, danach klingt es über ~250 Bilder ab (ruhige Szenen in Halbbild-Videos haben kaum Kämme, sollen den
     * Filter aber nicht ständig aus- und einschalten). g = gemessener Anteil (für Tests/Statistik).
     */
    val DEINT_STATE_FS: String = es3(
        "",
        """
        uniform sampler2D uComb;
        uniform sampler2D uState;
        uniform int uReset;
        out vec4 fragColor;

        void main() {
            float score = textureLod(uComb, vec2(0.5), 16.0).r;
            // Anteil kämmender Pixel (Mittel über das Bild, 8 Bit): bewegte feine Texturen in Vollbild-Videos erreichen ~0,8 %
            float now = smoothstep(0.008, 0.016, score);
            vec4 st = uReset == 1 ? vec4(0.0) : texelFetch(uState, ivec2(0), 0);
            // Beleg über mehrere Bilder (b): ein einzelnes auffälliges Bild (Schnitt, Sprung beim Spulen/Wiederholen,
            // feines Rauschen in schneller Bewegung) schaltet nicht ein – echter Zeilensprung kämmt in jedem bewegten Bild
            float ev = mix(st.b, now, 0.25);
            fragColor = vec4(max(smoothstep(0.5, 0.8, ev), st.r - 0.004), score, ev, 1.0);
        }
        """
    )

    /**
     * Deinterlacer (bewegungsadaptiv, ein Bild pro Videobild): Zeilen mit gerader Nummer (ein Halbbild) bleiben.
     * Die Zeilen des anderen Halbbilds werden nur dort neu berechnet, wo sie sich gegenüber dem vorigen Bild bewegt
     * haben und einen Kamm bilden oder deutlich von der Schätzung aus dem eigenen Halbbild abweichen – ruhige Stellen
     * behalten die volle Auflösung. Neu berechnet wird kantengerichtet (ELA, 5 Richtungen, 3er-Fenster), begrenzt auf
     * den Bereich der Nachbarzeilen. Wirkt nur, solange die Erkennung (uState) Zeilensprung meldet.
     */
    val DEINT_FS: String = es3(
        "",
        """
        uniform sampler2D uCur;
        uniform sampler2D uPrev;
        uniform sampler2D uState;
        uniform int uPrevOn;
        out vec4 fragColor;

        vec3 px(sampler2D t, int x, int y, ivec2 lim) {
            return texelFetch(t, clamp(ivec2(x, y), ivec2(0), lim), 0).rgb;
        }

        void main() {
            ivec2 lim = textureSize(uCur, 0) - ivec2(1);
            ivec2 p = ivec2(gl_FragCoord.xy);
            vec3 c = texelFetch(uCur, p, 0).rgb;
            float gate = smoothstep(0.0, 0.25, texelFetch(uState, ivec2(0), 0).r);
            if (gate <= 0.0 || (p.y & 1) == 0) {
                fragColor = vec4(c, 1.0);
                return;
            }
            int yu = p.y + 1 <= lim.y ? p.y + 1 : p.y - 1;
            int yd = p.y - 1;
            vec3 up = px(uCur, p.x, yu, lim);
            vec3 dn = px(uCur, p.x, yd, lim);
            // Bewegung gegenüber dem vorigen Bild (je Farbkanal); ruhige Stellen behalten die volle Auflösung
            float motion = 1.0;
            if (uPrevOn == 1) {
                vec3 m3 = max(abs(c - texelFetch(uPrev, p, 0).rgb),
                    max(abs(up - px(uPrev, p.x, yu, lim)), abs(dn - px(uPrev, p.x, yd, lim))));
                motion = smoothstep(0.015, 0.045, max(max(m3.r, m3.g), m3.b));
            }
            if (motion <= 0.0) {
                fragColor = vec4(c, 1.0);
                return;
            }
            // kantengerichtete Interpolation: Richtung mit dem kleinsten Unterschied über ein 3er-Fenster, senkrecht bevorzugt
            vec3 sp = 0.5 * (up + dn);
            float best = 1e9;
            for (int k = -2; k <= 2; k++) {
                float sad = 0.0;
                for (int j = -1; j <= 1; j++) {
                    sad += dot(abs(px(uCur, p.x + j + k, yu, lim) - px(uCur, p.x + j - k, yd, lim)), vec3(1.0));
                }
                sad += 0.06 * float(k * k);
                if (sad < best) {
                    best = sad;
                    sp = 0.5 * (px(uCur, p.x + k, yu, lim) + px(uCur, p.x - k, yd, lim));
                }
            }
            sp = clamp(sp, min(up, dn), max(up, dn));
            // ersetzen, wo die Zeile einen Kamm bildet (springt gegenüber beiden Nachbarzeilen, je Farbkanal – auch
            // reine Farbkämme) oder deutlich von der Schätzung aus dem eigenen Halbbild abweicht (schräge Kanten)
            vec3 t3 = max(c - max(up, dn), min(up, dn) - c);
            vec3 e3 = abs(c - sp);
            float w = max(smoothstep(0.015, 0.05, max(max(t3.r, t3.g), t3.b)), smoothstep(0.05, 0.14, max(max(e3.r, e3.g), e3.b)));
            w *= motion * gate;
            fragColor = vec4(mix(c, sp, w), 1.0);
        }
        """
    )

    /** Komponentenweiser 3x3-Median (entfernt Ausreißer im Bewegungsfeld). */
    val MEDIAN_FS: String = es3(
        "",
        """
        uniform sampler2D uFlow;
        out vec4 fragColor;

        void s2(inout vec2 a, inout vec2 b) {
            vec2 t = min(a, b);
            b = max(a, b);
            a = t;
        }

        vec2 at(ivec2 p, ivec2 sz) {
            return unpackFlow(texelFetch(uFlow, clamp(p, ivec2(0), sz - ivec2(1)), 0));
        }

        void main() {
            ivec2 sz = textureSize(uFlow, 0);
            ivec2 p = ivec2(gl_FragCoord.xy);
            vec2 v0 = at(p + ivec2(-1, -1), sz);
            vec2 v1 = at(p + ivec2( 0, -1), sz);
            vec2 v2 = at(p + ivec2( 1, -1), sz);
            vec2 v3 = at(p + ivec2(-1,  0), sz);
            vec2 v4 = at(p, sz);
            vec2 v5 = at(p + ivec2( 1,  0), sz);
            vec2 v6 = at(p + ivec2(-1,  1), sz);
            vec2 v7 = at(p + ivec2( 0,  1), sz);
            vec2 v8 = at(p + ivec2( 1,  1), sz);
            s2(v1, v2); s2(v4, v5); s2(v7, v8);
            s2(v0, v1); s2(v3, v4); s2(v6, v7);
            s2(v1, v2); s2(v4, v5); s2(v7, v8);
            s2(v0, v3); s2(v5, v8); s2(v4, v7);
            s2(v3, v6); s2(v1, v4); s2(v2, v5);
            s2(v4, v7); s2(v4, v2); s2(v6, v4);
            s2(v4, v2);
            fragColor = packFlow(v4);
        }
        """
    )

    /**
     * Aufgedeckte Flächen auffüllen: hinter schnell bewegten Objekten (Personen, Arme) gibt es im Raster-Bild
     * Pixel ohne Gegenstück im Suchbild. Die Suche liefert dort zufällige Vektoren, die Vordergrund-Textur
     * als Fleck („Blob“) ins Zwischenbild kopieren. Erkennung: die Zielstelle x+f(x) wird bereits von einem
     * Nachbarn mit eigenem, stimmigem Vektor beansprucht (doppelte Belegung). Ersatz: der Vektor des Nachbarn
     * im Ring (Abstand FILL_DIST), dessen Farbe am besten passt und der selbst nicht doppelt belegt ist.
     */
    val FILL_FS: String = es3(
        "#define FILL_DIST 6\n#define FILL_DC 0.10",
        """
        uniform sampler2D uPrev;
        uniform sampler2D uCurr;
        uniform sampler2D uFlow;
        uniform int uLod;
        out vec4 fragColor;

        ivec2 gSz;
        vec2 gPx;
        vec2 gRing[8];

        float maxc(vec3 v) { return max(max(v.r, v.g), v.b); }

        vec2 fAt(ivec2 p) {
            return unpackFlow(texelFetch(uFlow, clamp(p, ivec2(0), gSz - ivec2(1)), 0));
        }

        vec3 colAt(ivec2 p) {
            return textureLod(uCurr, (vec2(clamp(p, ivec2(0), gSz - ivec2(1))) + 0.5) / vec2(gSz), float(uLod)).rgb;
        }

        ivec2 dirOf(int d) {
            return d == 0 ? ivec2(1, 0) : d == 1 ? ivec2(-1, 0) : d == 2 ? ivec2(0, 1) : d == 3 ? ivec2(0, -1)
                : d == 4 ? ivec2(1, 1) : d == 5 ? ivec2(-1, -1) : d == 6 ? ivec2(1, -1) : ivec2(-1, 1);
        }

        // Toleranz in Pixeln der vollen Auflösung
        float tolOf(vec2 v) { return 3.0 + 0.15 * length(v * gPx); }

        // Beansprucht ein Pixel mit einem der Ring-Vektoren (deutlich ungleich v) die Stelle, auf die v von p aus zeigt?
        bool claimedBy(ivec2 p, vec2 v) {
            for (int d = 0; d < 8; d++) {
                vec2 u = gRing[d];
                float tol = tolOf(u);
                if (length((u - v) * gPx) < 2.0 * tol) continue;
                ivec2 y = ivec2(floor(vec2(p) + 0.5 + (v - u) * vec2(gSz)));
                if (y.x >= 0 && y.y >= 0 && y.x < gSz.x && y.y < gSz.y && length((fAt(y) - u) * gPx) < tol) return true;
            }
            return false;
        }

        void main() {
            gSz = textureSize(uFlow, 0);
            gPx = vec2(gSz * (1 << uLod));
            ivec2 p = ivec2(gl_FragCoord.xy);
            vec2 own = fAt(p);
            for (int d = 0; d < 8; d++) gRing[d] = fAt(p + dirOf(d) * FILL_DIST);
            if (!claimedBy(p, own)) {
                fragColor = packFlow(own);
                return;
            }
            vec3 me = colAt(p);
            float best = 1e9;
            vec2 bestV = own;
            for (int d = 0; d < 8; d++) {
                ivec2 q = p + dirOf(d) * FILL_DIST;
                vec2 v = gRing[d];
                if (length((v - own) * gPx) < 2.0 * tolOf(v)) continue;
                if (claimedBy(q, v)) continue; // Nachbar ist selbst ein Fehltreffer
                float dc = max(maxc(abs(colAt(p + dirOf(d) * (FILL_DIST / 2)) - me)), maxc(abs(colAt(q) - me)));
                if (dc < best) {
                    best = dc;
                    bestV = v;
                }
            }
            fragColor = packFlow(best < FILL_DC ? bestV : own);
        }
        """
    )

    /** Anzeige: Einzelbild / Überblendung / bewegungskompensiertes Zwischenbild + Zoom + Bildeinstellungen. */
    val DISPLAY_FS: String = es3(
        "",
        """
        uniform sampler2D uA;
        uniform sampler2D uB;
        uniform sampler2D uFlow;
        uniform sampler2D uFlowB;
        uniform sampler2D uCut;
        uniform int uDual;
        uniform int uPro;
        // Artefakt-Schutz an unsicheren Stellen: 0 = überblenden (alt), 1 = nächstes Originalbild, 2 = stark (früher)
        uniform int uMask;
        // Güte des Bewegungsfelds (Mittelwert in der obersten Mipmap), siehe CONF_FS
        uniform sampler2D uConf;
        uniform int uConfOn;
        uniform int uCutOn;
        uniform vec4 uRoi;
        uniform vec4 uRect;
        uniform float uT;
        uniform int uMode;
        uniform vec4 uAdj;
        uniform int uAdjOn;
        out vec4 fragColor;

        vec2 flowAt(sampler2D fl, vec2 uv) {
            ivec2 fsz = textureSize(fl, 0);
            vec2 pos = uv * vec2(fsz) - 0.5;
            vec2 i0 = floor(pos);
            vec2 fr = pos - i0;
            ivec2 a = ivec2(i0);
            ivec2 mx = fsz - ivec2(1);
            vec2 f00 = unpackFlow(texelFetch(fl, clamp(a, ivec2(0), mx), 0));
            vec2 f10 = unpackFlow(texelFetch(fl, clamp(a + ivec2(1, 0), ivec2(0), mx), 0));
            vec2 f01 = unpackFlow(texelFetch(fl, clamp(a + ivec2(0, 1), ivec2(0), mx), 0));
            vec2 f11 = unpackFlow(texelFetch(fl, clamp(a + ivec2(1, 1), ivec2(0), mx), 0));
            return mix(mix(f00, f10, fr.x), mix(f01, f11, fr.x), fr.y);
        }

        float maxc(vec3 v) { return max(max(v.r, v.g), v.b); }
        // Stillstand statt Bewegung? Nicht nur am Pixel prüfen (in feinen Texturen passt Stillstand dort oft zufällig),
        // sondern an den vier Nachbarn: steht der Bildteil wirklich (Logo, HUD, Untertitel), passt er dort ebenfalls.
        bool staticWins(vec2 uv, vec2 pa, vec2 pb, vec2 gx, vec2 gy) {
            vec2 p = 1.0 / vec2(textureSize(uA, 0));
            float sz = 0.0;
            float sw = 0.0;
            for (int i = 0; i < 4; i++) {
                vec2 o = i == 0 ? vec2(p.x, 0.0) : i == 1 ? vec2(-p.x, 0.0) : i == 2 ? vec2(0.0, p.y) : vec2(0.0, -p.y);
                sz += maxc(abs(textureGrad(uA, uv + o, gx, gy).rgb - textureGrad(uB, uv + o, gx, gy).rgb));
                sw += maxc(abs(textureGrad(uA, pa + o, gx, gy).rgb - textureGrad(uB, pb + o, gx, gy).rgb));
            }
            return sz < 0.2 && sz + 0.04 < sw;
        }
        vec3 median3(vec3 a, vec3 b, vec3 c) {
            return max(min(a, b), min(max(a, b), c));
        }

        vec3 adjust(vec3 c) {
            c = (c - 0.5) * uAdj.y + 0.5 + uAdj.x;
            float l = lumaOf(c);
            c = mix(vec3(l), c, uAdj.z);
            c = pow(clamp(c, 0.0, 1.0), vec3(1.0 / uAdj.w));
            return clamp(c, 0.0, 1.0);
        }

        void main() {
            // vuv: Position im ganzen Video; uv: Position im gespeicherten Ausschnitt (beim Zoomen nur der sichtbare Teil)
            vec2 vuv = (gl_FragCoord.xy - uRect.xy) / uRect.zw;
            vec2 uv = (vuv - uRoi.xy) / uRoi.zw;
            // LOD -0,5: leichtes Verkleinern (bis ~1,4×) nimmt die volle Auflösung statt halb weichgemischter Mipmaps
            vec2 gx = dFdx(uv) * 0.7071;
            vec2 gy = dFdy(uv) * 0.7071;
            if (vuv.x < 0.0 || vuv.y < 0.0 || vuv.x > 1.0 || vuv.y > 1.0) {
                fragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }
            vec3 c;
            // Szenenwechsel: zwischen zwei Einstellungen wird nichts gemorpht, sondern hart geschnitten
            float cut = 0.0;
            if (uCutOn == 1 && uMode >= 1) {
                cut = smoothstep(0.35, 0.5, textureLod(uCut, vec2(0.5), 16.0).r);
            }
            if (cut > 0.999) {
                c = uT < 0.5 ? textureGrad(uA, uv, gx, gy).rgb : textureGrad(uB, uv, gx, gy).rgb;
            } else if (uMode == 0) {
                c = textureGrad(uA, uv, gx, gy).rgb;
            } else if (uMode == 1) {
                vec3 a0 = textureGrad(uA, uv, gx, gy).rgb;
                vec3 b0 = textureGrad(uB, uv, gx, gy).rgb;
                c = mix(a0, b0, uT);
                if (uMask > 0) {
                    // Überblenden mit Schutz: wo sich die Bilder stark unterscheiden (bewegte Kanten), keine Doppelkontur
                    vec3 d0 = abs(a0 - b0);
                    float w0 = uMask == 2 ? smoothstep(0.05, 0.18, max(max(d0.r, d0.g), d0.b)) : smoothstep(0.10, 0.30, max(max(d0.r, d0.g), d0.b));
                    c = mix(c, uT < 0.5 ? a0 : b0, w0);
                }
            } else if (uDual == 1) {
                // Bidirektional: jede Seite löst ihre Warping-Gleichung per Fixpunkt-Iteration
                // (A-Seite mit G auf dem A-Raster, B-Seite mit F auf dem B-Raster).
                // Springt die Lösung, gibt es dort kein passendes Pixel (Verdeckung oder Fehlschätzung)
                // und die andere Seite übernimmt.
                vec2 fsz = vec2(textureSize(uA, 0));
                vec2 G0 = flowAt(uFlowB, uv);
                vec2 xa = uv - uT * G0;
                vec2 G1 = flowAt(uFlowB, xa);
                xa = uv - uT * G1;
                vec2 F0 = flowAt(uFlow, uv);
                vec2 xb = uv - (1.0 - uT) * F0;
                vec2 F1 = flowAt(uFlow, xb);
                xb = uv - (1.0 - uT) * F1;
                float jumpA = length((G1 - G0) * fsz) * uT;
                float jumpB = length((F1 - F0) * fsz) * (1.0 - uT);
                float relA = 1.0 - smoothstep(0.75, 3.0, jumpA);
                float relB = 1.0 - smoothstep(0.75, 3.0, jumpB);
                vec3 ca = textureGrad(uA, xa, gx, gy).rgb;
                vec3 cb = textureGrad(uB, xb, gx, gy).rgb;
                float wA = (1.0 - uT) * (relA + 0.02);
                float wB = uT * (relB + 0.02);
                vec3 d = abs(ca - cb);
                float diff = max(max(d.r, d.g), d.b) * relA * relB;
                vec3 a0 = textureGrad(uA, uv, gx, gy).rgb;
                vec3 b0 = textureGrad(uB, uv, gx, gy).rgb;
                if (uMask > 0) {
                    // feststehende Teile (Logo, HUD, Untertitel) über bewegtem Hintergrund
                    vec3 dz3 = abs(a0 - b0);
                    float dz = max(max(dz3.r, dz3.g), dz3.b);
                    if (dz < 0.05 && dz + 0.015 < diff && staticWins(uv, xa, xb, gx, gy)) { ca = a0; cb = b0; wA = 1.0 - uT; wB = uT; diff = dz; }
                }
                vec3 warped = (ca * wA + cb * wB) / (wA + wB);
                if (uMask > 0) {
                    // leicht uneinig (Drehung, Zoom): nicht halb-halb mischen, sondern zum näheren verschobenen Bild – keine Doppelkanten
                    warped = mix(warped, uT < 0.5 ? ca : cb, smoothstep(0.06, 0.16, diff));
                }
                float w = uMask == 2 ? smoothstep(0.08, 0.30, diff) : smoothstep(0.15, 0.45, diff);
                c = warped;
                if (w > 0.0) {
                    // unsicher: Median aus vorwärts, rückwärts und nächstem Originalbild – ein echtes Bild statt Überblendung
                    vec3 plain = uMask == 0 ? mix(a0, b0, uT) : median3(ca, cb, uT < 0.5 ? a0 : b0);
                    c = mix(warped, plain, w);
                }
            } else {
                vec2 f = flowAt(uFlow, uv);
                if (uPro == 1) {
                    // Präzises Warping: Vektor des B-Pixels verwenden, das zum Zeitpunkt t hier liegt
                    f = flowAt(uFlow, uv - (1.0 - uT) * f);
                    f = flowAt(uFlow, uv - (1.0 - uT) * f);
                }
                vec3 ca = textureGrad(uA, uv + uT * f, gx, gy).rgb;
                vec3 cb = textureGrad(uB, uv - (1.0 - uT) * f, gx, gy).rgb;
                vec3 d = abs(ca - cb);
                float diff = max(max(d.r, d.g), d.b);
                if (uMask > 0) {
                    // feststehende Teile (Logo, HUD, Untertitel) über bewegtem Hintergrund: oft „passt“ die Hintergrundbewegung
                    // zufällig, weil beide Proben neben der dünnen Schrift landen – Stillstand gewinnt, wenn er deutlich besser passt
                    vec3 za = textureGrad(uA, uv, gx, gy).rgb;
                    vec3 zb = textureGrad(uB, uv, gx, gy).rgb;
                    vec3 dz3 = abs(za - zb);
                    float dz = max(max(dz3.r, dz3.g), dz3.b);
                    if (dz < 0.05 && dz + 0.015 < diff && staticWins(uv, uv + uT * f, uv - (1.0 - uT) * f, gx, gy)) { diff = dz; ca = za; cb = zb; }
                }
                if (uMask > 0 && diff > 0.03) {
                    // Objektkanten: das grobe Bewegungsfeld mischt dort Objekt- und Hintergrundbewegung (Halos).
                    // Vektoren aus der Nachbarschaft ausprobieren; es gilt der, bei dem beide Originalbilder
                    // übereinstimmen. Passt keiner (echte Verdeckung), greift unten das Originalbild.
                    vec2 st = 2.0 / vec2(textureSize(uFlow, 0));
                    vec2 px = vec2(textureSize(uA, 0));
                    for (int k = 0; k < 8; k++) {
                        vec2 o = k == 0 ? vec2(-st.x, 0.0) : k == 1 ? vec2(st.x, 0.0) : k == 2 ? vec2(0.0, -st.y) : k == 3 ? vec2(0.0, st.y)
                            : k == 4 ? vec2(-st.x, -st.y) : k == 5 ? vec2(st.x, -st.y) : k == 6 ? vec2(-st.x, st.y) : vec2(st.x, st.y);
                        vec2 g = flowAt(uFlow, uv + o);
                        if (length((g - f) * px) < 0.75) continue;
                        vec3 ga = textureGrad(uA, uv + uT * g, gx, gy).rgb;
                        vec3 gb = textureGrad(uB, uv - (1.0 - uT) * g, gx, gy).rgb;
                        vec3 dg = abs(ga - gb);
                        float dd = max(max(dg.r, dg.g), dg.b);
                        if (dd < diff) {
                            diff = dd;
                            ca = ga;
                            cb = gb;
                        }
                    }
                }
                vec3 warped = mix(ca, cb, uT);
                if (uMask > 0) {
                    // leicht uneinig (Drehung, Zoom): nicht halb-halb mischen, sondern zum näheren verschobenen Bild – keine Doppelkanten
                    warped = mix(warped, uT < 0.5 ? ca : cb, smoothstep(0.06, 0.16, diff));
                }
                float w = uMask == 2 ? smoothstep(0.07, 0.26, diff) : smoothstep(0.12, 0.40, diff);
                c = warped;
                if (w > 0.0) {
                    vec3 a0 = textureGrad(uA, uv, gx, gy).rgb;
                    vec3 b0 = textureGrad(uB, uv, gx, gy).rgb;
                    // unsicher: Median aus vorwärts, rückwärts und nächstem Originalbild – ein echtes Bild statt Überblendung
                    vec3 plain = uMask == 0 ? mix(a0, b0, uT) : median3(ca, cb, uT < 0.5 ? a0 : b0);
                    c = mix(warped, plain, w);
                }
            }
            if (uMode == 2 && uMask > 0 && uConfOn == 1 && cut <= 0.999) {
                // Bewegungsschätzung im großen Teil des Bildes gescheitert -> Originalbild statt Matsch
                float bad = textureLod(uConf, vec2(0.5), 16.0).r;
                float g = uMask == 2 ? smoothstep(0.10, 0.25, bad) : smoothstep(0.18, 0.35, bad);
                if (g > 0.0) c = mix(c, uT < 0.5 ? textureGrad(uA, uv, gx, gy).rgb : textureGrad(uB, uv, gx, gy).rgb, g);
            }
            if (cut > 0.0 && cut <= 0.999) {
                c = mix(c, uT < 0.5 ? textureGrad(uA, uv, gx, gy).rgb : textureGrad(uB, uv, gx, gy).rgb, cut);
            }
            if (uAdjOn == 1) {
                c = adjust(c);
            }
            fragColor = vec4(c, 1.0);
        }
        """
    )

    /**
     * Upscaler (Bildschirmauflösung), auf Mobil-GPUs optimiert:
     *  - Catmull-Rom (bikubisch) über 9 bilineare Abtastungen statt 16 Einzeltexel
     *  - kantenadaptiv: Gradient aus den 4 nächsten Texeln, an echten Kanten 2 zusätzliche
     *    Abtastungen entlang der Kante (glättet Treppen) + teilweises Anti-Ringing – nur beim Vergrößern
     *    (ab 1,25×; bei 1:1 gibt es keine Treppen, Glätten würde nur weichzeichnen)
     *  - Schärfung (kontrastadaptive Unscharfmaske im Raster der Quelle, 5 Abtastungen): wirkt bei jeder
     *    Skalierung, auch 1:1; an harten Kanten schwächer, begrenzt auf die Nachbarschaft (keine Säume)
     * Keine Arrays, keine Schleifen -> kein Register-Spilling.
     */
    val UPSCALE_FS: String = es3(
        "",
        """
        uniform sampler2D uSrc;
        uniform vec4 uRect;
        uniform vec4 uSrcRect;
        uniform int uKernel;
        uniform float uSharp;
        out vec4 fragColor;

        vec3 tex(vec2 p) {
            return textureLod(uSrc, p, 0.0).rgb;
        }

        void main() {
            vec2 ouv = (gl_FragCoord.xy - uRect.xy) / uRect.zw;
            if (ouv.x < 0.0 || ouv.y < 0.0 || ouv.x > 1.0 || ouv.y > 1.0) {
                fragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }
            // Quell-Teilrechteck (beim Zoomen nur der sichtbare Ausschnitt)
            vec2 uv = uSrcRect.xy + ouv * uSrcRect.zw;
            ivec2 isz = textureSize(uSrc, 0);
            vec2 fsz = vec2(isz);
            vec2 inv = 1.0 / fsz;
            // Vergrößerung (Ausgabepixel je Quelltexel): 1 = 1:1
            vec2 magv = uRect.zw / (uSrcRect.zw * fsz);
            float mag = min(magv.x, magv.y);

            // --- Catmull-Rom mit 9 bilinearen Abtastungen
            vec2 sp = uv * fsz;
            vec2 tc1 = floor(sp - 0.5) + 0.5;
            vec2 f = sp - tc1;
            vec2 f2 = f * f;
            vec2 f3 = f2 * f;
            vec2 w0 = f2 - 0.5 * (f3 + f);
            vec2 w1 = 1.5 * f3 - 2.5 * f2 + 1.0;
            vec2 w3 = 0.5 * (f3 - f2);
            vec2 w2 = 1.0 - w0 - w1 - w3;
            vec2 w12 = w1 + w2;
            vec2 t0 = (tc1 - 1.0) * inv;
            vec2 t3 = (tc1 + 2.0) * inv;
            vec2 t12 = (tc1 + w2 / w12) * inv;
            vec3 res =
                (tex(vec2(t0.x, t0.y)) * w0.x + tex(vec2(t12.x, t0.y)) * w12.x + tex(vec2(t3.x, t0.y)) * w3.x) * w0.y +
                (tex(vec2(t0.x, t12.y)) * w0.x + tex(vec2(t12.x, t12.y)) * w12.x + tex(vec2(t3.x, t12.y)) * w3.x) * w12.y +
                (tex(vec2(t0.x, t3.y)) * w0.x + tex(vec2(t12.x, t3.y)) * w12.x + tex(vec2(t3.x, t3.y)) * w3.x) * w3.y;

            // --- die 4 nächsten Texel (Kanten, Anti-Ringing)
            ivec2 b = ivec2(tc1 - 0.5);
            ivec2 mx = isz - ivec2(1);
            vec3 c00 = texelFetch(uSrc, clamp(b, ivec2(0), mx), 0).rgb;
            vec3 c10 = texelFetch(uSrc, clamp(b + ivec2(1, 0), ivec2(0), mx), 0).rgb;
            vec3 c01 = texelFetch(uSrc, clamp(b + ivec2(0, 1), ivec2(0), mx), 0).rgb;
            vec3 c11 = texelFetch(uSrc, clamp(b + ivec2(1, 1), ivec2(0), mx), 0).rgb;
            vec3 lo = min(min(c00, c10), min(c01, c11));
            vec3 hi = max(max(c00, c10), max(c01, c11));

            // Kantenglättung nur beim echten Vergrößern (bei 1:1 gibt es keine Treppen – nur Unschärfe)
            float magW = smoothstep(1.25, 2.0, mag);
            if (uKernel == 1 && magW > 0.0) {
                float l00 = lumaOf(c00);
                float l10 = lumaOf(c10);
                float l01 = lumaOf(c01);
                float l11 = lumaOf(c11);
                vec2 g = vec2((l10 - l00) + (l11 - l01), (l01 - l00) + (l11 - l10)) * 0.5;
                float len = length(g);
                float edge = smoothstep(0.05, 0.2, len) * magW;
                if (edge > 0.0) {
                    vec2 d = vec2(-g.y, g.x) / len * 0.85 * inv;
                    vec3 along = 0.5 * (tex(uv + d) + tex(uv - d));
                    res = mix(res, 0.5 * (res + along), edge * 0.6);
                    res = mix(res, clamp(res, lo, hi), edge * 0.5);
                }
            }

            if (uSharp > 0.0) {
                // Unscharfmaske im Raster der Quelle (wirkt auch 1:1): Bild minus Weichzeichnung der Nachbarn
                vec3 n = tex(uv + vec2(0.0, inv.y));
                vec3 s = tex(uv - vec2(0.0, inv.y));
                vec3 e = tex(uv + vec2(inv.x, 0.0));
                vec3 w = tex(uv - vec2(inv.x, 0.0));
                vec3 blur = 0.25 * (n + s + e + w);
                vec3 c = tex(uv);
                vec3 nlo = min(min(min(n, s), min(e, w)), c);
                vec3 nhi = max(max(max(n, s), max(e, w)), c);
                vec3 dd = nhi - nlo;
                float contrast = max(max(dd.r, dd.g), dd.b);
                // kontrastadaptiv: an harten Kanten weniger (keine Säume), in Flächen mit Rauschen etwas weniger
                float amount = 2.0 * uSharp * (1.0 - 0.75 * smoothstep(0.25, 0.8, contrast)) * smoothstep(0.004, 0.03, contrast);
                vec3 sharp = res + (c - blur) * amount;
                float k = 0.06 * uSharp;
                res = clamp(sharp, min(lo, nlo) - k, max(hi, nhi) + k);
            }
            fragColor = vec4(clamp(res, 0.0, 1.0), 1.0);
        }
        """
    )

    /** Helligkeit (BT.709) für mpv-LUMA-Shader. */
    val LUMA_IN_FS: String = es3(
        "",
        """
        uniform sampler2D uSrc;
        out vec4 fragColor;

        void main() {
            vec3 c = texelFetch(uSrc, ivec2(gl_FragCoord.xy), 0).rgb;
            fragColor = vec4(dot(c, vec3(0.2126, 0.7152, 0.0722)), 0.0, 0.0, 1.0);
        }
        """
    )

    /** Hochgerechnete Helligkeit + Farbe aus bikubischer Vergrößerung (Farbdifferenzen bleiben erhalten). */
    val LUMA_COMBINE_FS: String = es3(
        "",
        """
        uniform sampler2D uSrc;
        uniform sampler2D uLuma;
        uniform vec2 uOutSize;
        uniform vec2 uLumaOff; // Pixelversatz des Netzes (z. B. NNEDI3), normiert
        out vec4 fragColor;

        vec3 tex(vec2 p) {
            return textureLod(uSrc, p, 0.0).rgb;
        }

        void main() {
            vec2 uv = gl_FragCoord.xy / uOutSize;
            vec2 fsz = vec2(textureSize(uSrc, 0));
            vec2 inv = 1.0 / fsz;
            vec2 sp = uv * fsz;
            vec2 tc1 = floor(sp - 0.5) + 0.5;
            vec2 f = sp - tc1;
            vec2 f2 = f * f;
            vec2 f3 = f2 * f;
            vec2 w0 = f2 - 0.5 * (f3 + f);
            vec2 w1 = 1.5 * f3 - 2.5 * f2 + 1.0;
            vec2 w3 = 0.5 * (f3 - f2);
            vec2 w2 = 1.0 - w0 - w1 - w3;
            vec2 w12 = w1 + w2;
            vec2 t0 = (tc1 - 1.0) * inv;
            vec2 t3 = (tc1 + 2.0) * inv;
            vec2 t12 = (tc1 + w2 / w12) * inv;
            vec3 rgb =
                (tex(vec2(t0.x, t0.y)) * w0.x + tex(vec2(t12.x, t0.y)) * w12.x + tex(vec2(t3.x, t0.y)) * w3.x) * w0.y +
                (tex(vec2(t0.x, t12.y)) * w0.x + tex(vec2(t12.x, t12.y)) * w12.x + tex(vec2(t3.x, t12.y)) * w3.x) * w12.y +
                (tex(vec2(t0.x, t3.y)) * w0.x + tex(vec2(t12.x, t3.y)) * w12.x + tex(vec2(t3.x, t3.y)) * w3.x) * w3.y;
            float y = (uLumaOff.x == 0.0 && uLumaOff.y == 0.0)
                ? texelFetch(uLuma, ivec2(gl_FragCoord.xy), 0).r
                : textureLod(uLuma, uv + uLumaOff, 0.0).r;
            float yb = dot(rgb, vec3(0.2126, 0.7152, 0.0722));
            fragColor = vec4(clamp(rgb + (y - yb), 0.0, 1.0), 1.0);
        }
        """
    )

    /** 1:1-Kopie einer bildschirmgroßen Textur (zwischengespeichertes Upscaling). */
    val BLIT_FS: String = es3(
        "",
        """
        uniform sampler2D uTex;
        out vec4 fragColor;

        void main() {
            fragColor = texelFetch(uTex, ivec2(gl_FragCoord.xy), 0);
        }
        """
    )

    private fun glFloat(v: Float): String {
        val s = String.format(java.util.Locale.US, "%.6f", v)
        return s
    }
}
