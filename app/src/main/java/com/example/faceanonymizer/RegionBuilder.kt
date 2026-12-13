package com.example.faceanonymizer

import android.graphics.Bitmap

/**
 * Z vyhlazených tváří vyrobí anonymizované oblasti (tvar + případně zpracovaný výřez).
 * Společné pro živý náhled / záznam i pro offline zpracování videa.
 */
object RegionBuilder {
    class FaceRegions(val face: FaceTracker.TrackedFace, val regions: List<AnonymizedRegion>)

    /**
     * Oblasti pro každou tvář. Při zapnutém vyhlazování se oblast zvětší úměrně rychlosti tváře
     * (rychlý pohyb nesmí odkrýt okraj).
     */
    fun build(
        bitmap: Bitmap,
        faces: List<FaceTracker.TrackedFace>,
        settings: AnonymizationSettings,
        seed: Long,
        pads: PadSmoother? = null,
        nowMs: Long = seed,
    ): List<FaceRegions> {
        if (settings.mode == AnonymizationMode.NONE) return emptyList()
        val result = ArrayList<FaceRegions>(faces.size)
        val mask: Bitmap? = if (settings.mode == AnonymizationMode.MASK_IMAGE) MaskProvider.bitmap(settings) else null
        val maskAspect = mask?.let { it.width / it.height.toFloat() } ?: 1f
        for (face in faces) {
            val shapes = LandmarkRegionCalculator.shapesFor(
                face.landmarks,
                bitmap.width,
                bitmap.height,
                settings.mode,
                settings.target,
                maskAspect,
            )
            // Naměřený box tváře v pixelech: strop velikosti oblasti (RegionLimits, od 1.7.1).
            val fb = face.bounds
            val faceBox = FloatRect(
                fb.left * bitmap.width, fb.top * bitmap.height,
                fb.right * bitmap.width, fb.bottom * bitmap.height,
            )
            val rawPad = if (settings.smoothing) MotionPrediction.velocityPad(face.speed) else 0f
            // Od 1.7: zvětšení podle rychlosti roste hned, ale zmenšuje se pozvolna (oblast nepulzuje).
            val pad = if (settings.smoothing && pads != null) pads.smooth(face.id, rawPad, nowMs) else rawPad
            val alpha = face.alpha.coerceIn(0f, 1f)
            val regions = shapes.map { shape ->
                val grown = if (pad > 0f) shape.scaled(1f + pad) else shape
                val padded = RegionLimits.clamp(grown, faceBox, bitmap.width.toFloat(), bitmap.height.toFloat())
                val region = if (mask != null) {
                    AnonymizedRegion(padded, mask, settings.mode, settings.color, ownsBitmap = false)
                } else {
                    buildRegion(bitmap, padded, settings, seed)
                }
                if (alpha < 1f) region.copy(alpha = alpha) else region
            }
            // Od 1.9: tvář u okraje snímku → navíc obdélník až k okraji (useknutá část nezůstane odkrytá).
            // Kreslí se POD vlastní oblast (maska / smajlík zůstane navrchu). Ne u cíle „Oči“.
            val edge = edgeRegion(bitmap, face, regions, settings, seed, alpha)
            result += FaceRegions(face, if (edge != null) listOf(edge) + regions else regions)
        }
        return result
    }

    /**
     * Oblasti posunuté o předpověď polohy (jen pro náhled; do záznamu jdou nepředpovídané,
     * protože snímek a jeho landmarky jsou ze stejného okamžiku).
     */
    fun predicted(faceRegions: List<FaceRegions>, leadMs: Long, imageWidth: Int, imageHeight: Int): List<AnonymizedRegion> {
        val out = ArrayList<AnonymizedRegion>()
        for (fr in faceRegions) {
            val dx = if (fr.face.held) 0f else MotionPrediction.shift(fr.face.vx, leadMs) * imageWidth
            val dy = if (fr.face.held) 0f else MotionPrediction.shift(fr.face.vy, leadMs) * imageHeight
            if (dx == 0f && dy == 0f) {
                out += fr.regions
            } else {
                for (region in fr.regions) out += region.copy(shape = region.shape.translated(dx, dy))
            }
        }
        return out
    }

    /**
     * Oblasti textu / SPZ z normalizovaných obdélníků. Režimy bez smyslu pro text
     * (pruh přes oči, smajlík, oválné rozostření) se nahradí pixelací; režim Žádný nic nekreslí.
     */
    fun buildText(
        bitmap: Bitmap,
        rects: List<FloatRect>,
        settings: AnonymizationSettings,
        seed: Long,
    ): List<AnonymizedRegion> {
        if (settings.mode == AnonymizationMode.NONE || settings.textMode == TextMode.OFF || rects.isEmpty()) {
            return emptyList()
        }
        return buildBoxes(bitmap, rects, settings, seed)
    }

    /**
     * Obdélníkové oblasti (text, SPZ, ruční oblasti z editoru videa) v režimu vhodném pro obdélník
     * ([TextRegionPlanner.textRenderMode]). [rects] jsou normalizované.
     */
    fun buildBoxes(
        bitmap: Bitmap,
        rects: List<FloatRect>,
        settings: AnonymizationSettings,
        seed: Long,
    ): List<AnonymizedRegion> {
        if (settings.mode == AnonymizationMode.NONE || rects.isEmpty()) return emptyList()
        val textSettings = settings.copy(mode = TextRegionPlanner.textRenderMode(settings.mode))
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        return rects.mapNotNull { n ->
            val px = FloatRect(n.left * w, n.top * h, n.right * w, n.bottom * h).clip(w, h)
            if (px.isValid()) buildRegion(bitmap, RegionShape.Box(px), textSettings, seed) else null
        }
    }

    fun flatten(faceRegions: List<FaceRegions>): List<AnonymizedRegion> = faceRegions.flatMap { it.regions }

    /**
     * Oblasti celých postav (od 1.7). Postava, ve které je jen vyřazená tvář („Jen já“), se vynechá.
     * Tvary vázané na obličej se kreslí pixelací ([PersonRegions.renderMode]).
     */
    fun buildPersons(
        bitmap: Bitmap,
        persons: List<PersonTracker.Person>,
        settings: AnonymizationSettings,
        seed: Long,
        excludedFaces: List<FloatRect>,
        otherFaces: List<FloatRect>,
    ): List<AnonymizedRegion> {
        if (settings.mode == AnonymizationMode.NONE || !settings.wholeBody || persons.isEmpty()) return emptyList()
        val personSettings = settings.copy(mode = PersonRegions.renderMode(settings.mode))
        return persons.mapNotNull { p ->
            if (PersonRegions.shouldSkip(p.box, excludedFaces, otherFaces)) return@mapNotNull null
            val px = PersonRegions.pixelBox(p.box, bitmap.width, bitmap.height) ?: return@mapNotNull null
            val region = buildRegion(bitmap, RegionShape.Box(px), personSettings, seed)
            if (p.alpha < 1f) region.copy(alpha = p.alpha) else region
        }
    }

    private fun edgeRegion(
        bitmap: Bitmap,
        face: FaceTracker.TrackedFace,
        regions: List<AnonymizedRegion>,
        settings: AnonymizationSettings,
        seed: Long,
        alpha: Float,
    ): AnonymizedRegion? {
        if (regions.isEmpty() || settings.mode.resolveTarget(settings.target) == AnonymizationTarget.EYES) return null
        if (!EdgePolicy.touchesEdge(face.bounds, EdgePolicy.EXTEND_MARGIN)) return null
        var union = regions[0].shape.bounds
        for (i in 1 until regions.size) union = FaceFusion.union(union, regions[i].shape.bounds)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val ext = EdgePolicy.extendToBorder(union.clip(w, h), w, h) ?: return null
        val edgeSettings = settings.copy(mode = TextRegionPlanner.textRenderMode(settings.mode))
        val region = buildRegion(bitmap, RegionShape.Box(ext), edgeSettings, seed)
        return if (alpha < 1f) region.copy(alpha = alpha) else region
    }

    private fun buildRegion(
        bitmap: Bitmap,
        shape: RegionShape,
        settings: AnonymizationSettings,
        seed: Long,
    ): AnonymizedRegion {
        val mode = settings.mode
        val needsBitmap = mode == AnonymizationMode.BLUR ||
            mode == AnonymizationMode.PIXELATE ||
            mode == AnonymizationMode.OVAL_BLUR ||
            mode == AnonymizationMode.GLITCH
        if (!needsBitmap) {
            return AnonymizedRegion(shape, bitmap = null, mode = mode, color = settings.color)
        }
        val crop = Anonymizer.crop(bitmap, shape.bounds)
        val processed = if (crop != null) Anonymizer.apply(crop, mode, settings.intensity, seed) else null
        if (crop != null && crop !== bitmap && crop !== processed) {
            crop.recycle()
        }
        return AnonymizedRegion(shape, bitmap = processed, mode = mode, color = settings.color)
    }
}
