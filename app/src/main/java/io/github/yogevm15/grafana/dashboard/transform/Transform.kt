package io.github.yogevm15.grafana.dashboard.transform

import io.github.yogevm15.grafana.dashboard.frame.Frame
import io.github.yogevm15.grafana.dashboard.model.Transformation
import io.github.yogevm15.grafana.dashboard.vars.Interpolator
import java.time.ZoneId

class TransformEnv(val interpolator: Interpolator = Interpolator.None, val zone: ZoneId = ZoneId.systemDefault(), val from: Long = 0, val to: Long = 0)

/** A transformation this app doesn't have. */
class UnsupportedTransformation(val id: String) : Exception("The transformation \"$id\" isn't available here.")

/** Runs the panel's transformations one after another. */
fun applyTransformations(frames: List<Frame>, transformations: List<Transformation>, env: TransformEnv): List<Frame> =
    // TODO(transform)
    frames
