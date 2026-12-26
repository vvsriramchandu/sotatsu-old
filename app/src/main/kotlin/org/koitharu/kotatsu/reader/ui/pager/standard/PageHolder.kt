package org.koitharu.kotatsu.reader.ui.pager.standard

import android.annotation.SuppressLint
import android.graphics.PointF
import android.os.Build
import android.view.Gravity
import android.view.RoundedCorner
import android.view.View
import android.view.WindowInsets
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.graphics.RectF
import android.net.Uri
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.koitharu.kotatsu.reader.ui.pager.reversed.ReversedPageHolder
import org.koitharu.kotatsu.reader.ui.panel.PanelDetector
import android.widget.FrameLayout
import androidx.annotation.RequiresApi
import androidx.core.view.OnApplyWindowInsetsListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.setMargins
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.LifecycleOwner
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.exceptions.resolve.ExceptionResolver
import org.koitharu.kotatsu.core.model.ZoomMode
import org.koitharu.kotatsu.core.os.NetworkState
import org.koitharu.kotatsu.core.ui.widgets.ZoomControl
import org.koitharu.kotatsu.databinding.ItemPageBinding
import org.koitharu.kotatsu.reader.domain.PageLoader
import org.koitharu.kotatsu.reader.ui.config.ReaderSettings
import org.koitharu.kotatsu.reader.ui.pager.BasePageHolder
import org.koitharu.kotatsu.reader.ui.pager.ReaderPage

open class PageHolder(
	owner: LifecycleOwner,
	binding: ItemPageBinding,
	loader: PageLoader,
	readerSettingsProducer: ReaderSettings.Producer,
	networkState: NetworkState,
	exceptionResolver: ExceptionResolver,
) : BasePageHolder<ItemPageBinding>(
	binding = binding,
	loader = loader,
	readerSettingsProducer = readerSettingsProducer,
	networkState = networkState,
	exceptionResolver = exceptionResolver,
	lifecycleOwner = owner,
), ZoomControl.ZoomControlListener, OnApplyWindowInsetsListener {

	override val ssiv = binding.ssiv

	private var panelJob: Job? = null
	private var panelKey: Pair<Uri, android.graphics.Rect?>? = null
	private var panels: List<RectF> = emptyList()
	private var panelIndex = -1

	/** Panel positions assume the whole page is fitted on screen. */
	protected val zoomMode: ZoomMode
		get() = if (settings.isPanelByPanelEnabled) ZoomMode.FIT_CENTER else settings.zoomMode

	protected fun preparePanels() {
		panelIndex = -1
		val uri = viewModel.shownImage
		if (!settings.isPanelByPanelEnabled || uri == null || viewModel.shownMask != null) {
			clearPanels()
			return
		}
		val region = viewModel.shownRegion
		val key = uri to region
		if (key == panelKey) return
		clearPanels()
		panelKey = key
		val rtl = this is ReversedPageHolder
		panelJob = lifecycleScope.launch {
			try {
				panels = PanelDetector.detect(context.applicationContext, uri, region, rtl)
			} catch (e: CancellationException) {
				throw e
			} catch (e: Throwable) {
				// Without panels the page simply turns as usual
				e.printStackTrace()
			}
		}
	}

	private fun clearPanels() {
		panelJob?.cancel()
		panelKey = null
		panels = emptyList()
		panelIndex = -1
	}

	/** Moves to the next or previous panel. Returns false when the page should turn instead. */
	fun stepPanel(forward: Boolean): Boolean {
		if (!settings.isPanelByPanelEnabled || !ssiv.isReady || panels.isEmpty()) return false
		val steps = splitWidePanels(panels, this is ReversedPageHolder)
		val next = panelIndex + if (forward) 1 else -1
		if (next < -1 || next > steps.lastIndex) return false
		showPanel(steps.getOrNull(next))
		panelIndex = next
		return true
	}

	private fun splitWidePanels(list: List<RectF>, rtl: Boolean): List<RectF> = list.flatMap { panel ->
		val width = panel.width() * ssiv.sWidth
		val height = panel.height() * ssiv.sHeight
		if (panel.width() >= 0.6f && width >= height * 1.5f && ssiv.height / height >= ssiv.width / width * 1.7f) {
			val part = panel.width() / 1.7f
			val left = RectF(panel.left, panel.top, panel.left + part, panel.bottom)
			val right = RectF(panel.right - part, panel.top, panel.right, panel.bottom)
			if (rtl) listOf(right, left) else listOf(left, right)
		} else {
			listOf(panel)
		}
	}

	private fun showPanel(panel: RectF?) {
		val scale: Float
		val center: PointF
		if (panel == null) {
			scale = ssiv.minScale
			center = PointF(ssiv.sWidth / 2f, ssiv.sHeight / 2f)
		} else {
			val fit = minOf(ssiv.width / (panel.width() * ssiv.sWidth), ssiv.height / (panel.height() * ssiv.sHeight))
			scale = (fit * 0.95f).coerceIn(ssiv.minScale, maxOf(ssiv.minScale, ssiv.maxScale))
			center = PointF(panel.centerX() * ssiv.sWidth, panel.centerY() * ssiv.sHeight)
		}
		ssiv.animateScaleAndCenter(scale, center)?.apply {
			withDuration(350L)
			withInterpolator(AccelerateDecelerateInterpolator())
			start()
		}
	}

	override fun onResume() {
		super.onResume()
		// A page come back to is shown whole again
		if (panelIndex != -1 && ssiv.isReady) {
			showPanel(null)
			panelIndex = -1
		}
	}

	override fun onRecycled() {
		clearPanels()
		super.onRecycled()
	}

	init {
		ViewCompat.setOnApplyWindowInsetsListener(binding.root, this)
	}

	override fun onApplyWindowInsets(
		v: View,
		insets: WindowInsetsCompat
	): WindowInsetsCompat {
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
			insets.toWindowInsets()?.let {
				applyRoundedCorners(it)
			}
		}
		return insets
	}

	override fun onConfigChanged(settings: ReaderSettings) {
		super.onConfigChanged(settings)
		binding.textViewNumber.isVisible = settings.isPagesNumbersEnabled
	}

	@SuppressLint("SetTextI18n")
	override fun onBind(data: ReaderPage) {
		super.onBind(data)
		binding.textViewNumber.text = (data.index + 1).toString()
	}

	override fun onReady() {
		binding.ssiv.maxScale = 2f * maxOf(
			binding.ssiv.width / binding.ssiv.sWidth.toFloat(),
			binding.ssiv.height / binding.ssiv.sHeight.toFloat(),
		)
		binding.ssiv.colorFilter = settings.colorFilter?.toColorFilter()
		when (zoomMode) {
			ZoomMode.FIT_CENTER -> {
				binding.ssiv.minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE
				binding.ssiv.resetScaleAndCenter()
			}

			ZoomMode.FIT_HEIGHT -> {
				binding.ssiv.minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_CUSTOM
				binding.ssiv.minScale = binding.ssiv.height / binding.ssiv.sHeight.toFloat()
				binding.ssiv.setScaleAndCenter(
					binding.ssiv.minScale,
					PointF(0f, binding.ssiv.sHeight / 2f),
				)
			}

			ZoomMode.FIT_WIDTH -> {
				binding.ssiv.minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_CUSTOM
				binding.ssiv.minScale = binding.ssiv.width / binding.ssiv.sWidth.toFloat()
				binding.ssiv.setScaleAndCenter(
					binding.ssiv.minScale,
					PointF(binding.ssiv.sWidth / 2f, 0f),
				)
			}

			ZoomMode.KEEP_START -> {
				binding.ssiv.minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE
				binding.ssiv.setScaleAndCenter(
					binding.ssiv.maxScale,
					PointF(0f, 0f),
				)
			}
		}
		preparePanels()
	}

	override fun onZoomIn() {
		scaleBy(1.2f)
	}

	override fun onZoomOut() {
		scaleBy(0.8f)
	}

	@SuppressLint("RtlHardcoded")
	@RequiresApi(Build.VERSION_CODES.S)
	protected open fun applyRoundedCorners(insets: WindowInsets) {
		binding.textViewNumber.updateLayoutParams<FrameLayout.LayoutParams> {
			val baseMargin = context.resources.getDimensionPixelOffset(R.dimen.margin_small)
			val absoluteGravity = Gravity.getAbsoluteGravity(gravity, layoutDirection)
			val corner = when {
				absoluteGravity and Gravity.LEFT == Gravity.LEFT -> {
					insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_LEFT)
				}

				absoluteGravity and Gravity.RIGHT == Gravity.RIGHT -> {
					insets.getRoundedCorner(RoundedCorner.POSITION_BOTTOM_RIGHT)
				}

				else -> {
					null
				}
			}
			setMargins(baseMargin + (corner?.radius ?: 0))
		}
	}

	private fun scaleBy(factor: Float) {
		val ssiv = binding.ssiv
		val center = ssiv.getCenter() ?: return
		val newScale = ssiv.scale * factor
		ssiv.animateScaleAndCenter(newScale, center)?.apply {
			withDuration(ssiv.resources.getInteger(android.R.integer.config_shortAnimTime).toLong())
			withInterpolator(DecelerateInterpolator())
			start()
		}
	}
}
