package ir.faipco.portal

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.ViewCompat

internal enum class SetupTone { NEUTRAL, SUCCESS, WARNING, ERROR }

/** Presentation only: requirements and actual Android grants are supplied separately by the activity. */
internal data class SetupRowModel(
    val key: String,
    val title: String,
    val description: String,
    val status: String,
    val tone: SetupTone,
    val required: Boolean,
    val icon: Int,
    val actionLabel: String,
    val actionable: Boolean,
    val requirementLabel: String = if (required) "الزامی" else "اختیاری",
)

internal data class SetupScreenState(
    val summary: String,
    val explanation: String,
    val rows: List<SetupRowModel>,
    val primaryLabel: String,
    val footer: String,
    val account: SetupRowModel? = null,
    val warning: String? = null,
    val locationDisclosure: Boolean = true,
)

/** Native, RTL portal styling. It never grants permissions, changes policy, or reads browser state. */
internal class SetupScreen(
    context: Context,
    private val onAction: (String) -> Unit,
    onContinue: () -> Unit,
    initiallyExpanded: Boolean,
) : LinearLayout(context) {
    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
    private fun color(id: Int) = ContextCompat.getColor(context, id)
    private val regular = ResourcesCompat.getFont(context, R.font.vazirmatn_regular) ?: Typeface.DEFAULT
    private val semibold = ResourcesCompat.getFont(context, R.font.vazirmatn_semibold) ?: Typeface.DEFAULT_BOLD
    private val bold = ResourcesCompat.getFont(context, R.font.vazirmatn_bold) ?: Typeface.DEFAULT_BOLD
    var optionalExpanded = initiallyExpanded
        private set
    private var structure: List<Pair<String, Boolean>>? = null
    private val rowViews = mutableMapOf<String, PermissionRow>()

    private fun text(size: Float, weight: Int = 400, tint: Int = R.color.setup_text) = TextView(context).apply {
        textSize = size
        typeface = when (weight) { 700 -> bold; 600 -> semibold; else -> regular }
        setTextColor(color(tint))
        gravity = Gravity.START
        textDirection = View.TEXT_DIRECTION_RTL
        setLineSpacing(dp(1).toFloat(), 1.2f)
        includeFontPadding = true
    }

    private fun shape(fill: Int, radius: Int = 12, border: Int? = null) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (border != null) setStroke(dp(1), border)
    }

    private fun column() = LinearLayout(context).apply { orientation = VERTICAL }
    private fun row() = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private fun matchWrap() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    private fun space(parent: LinearLayout, height: Int) { parent.addView(View(context), LayoutParams(1, dp(height))) }

    private fun button(primary: Boolean = false) = AppCompatButton(context).apply {
        typeface = semibold
        textSize = 14f
        isAllCaps = false
        minimumHeight = dp(48)
        minHeight = dp(48)
        minimumWidth = 0
        minWidth = 0
        setPadding(dp(16), dp(10), dp(16), dp(10))
        setTextColor(color(if (primary) R.color.setup_on_primary else R.color.setup_primary))
        backgroundTintList = null
        supportBackgroundTintList = null
        val fill = color(if (primary) R.color.setup_primary else R.color.setup_primary_soft)
        background = RippleDrawable(ColorStateList.valueOf(color(R.color.setup_ripple)), shape(fill, 6), null)
        stateListAnimator = null
        gravity = Gravity.CENTER
        textDirection = View.TEXT_DIRECTION_RTL
    }

    private fun icon(resource: Int, tint: Int = R.color.setup_primary) = ImageView(context).apply {
        setImageResource(resource)
        imageTintList = ColorStateList.valueOf(color(tint))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun heading(label: String) = text(16f, 700).apply {
        text = label
        ViewCompat.setAccessibilityHeading(this, true)
    }

    private val summaryView = text(16f, 700)
    private val explanationView = text(14f, tint = R.color.setup_muted)
    private val warningView = text(13f, 600, R.color.setup_warning).apply {
        id = R.id.setup_status_message
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = shape(color(R.color.setup_warning_soft))
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        visibility = GONE
    }
    private val accountGroup = column()
    private val requiredGroup = column()
    private val requiredList = column()
    private val optionalGroup = column()
    private val optionalList = column()
    private val optionalToggle = button().apply {
        id = R.id.setup_optional_toggle
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        background = RippleDrawable(ColorStateList.valueOf(color(R.color.setup_ripple)), shape(color(R.color.setup_surface), 12, color(R.color.setup_border)), null)
    }
    private val disclosure = text(13f, tint = R.color.setup_muted).apply {
        text = "برای ثبت خودکار ورود و خروج، اپ از موقعیت گوشی در پس‌زمینه، حتی هنگام بسته‌بودن اپ، استفاده می‌کند. فعال‌سازی این دسترسی‌ها با تأیید شما در اندروید انجام می‌شود."
        setPadding(dp(2), dp(12), dp(2), dp(4))
    }
    private val footerView = text(12f, tint = R.color.setup_muted)
    private val mainButton = button(primary = true).apply { id = R.id.setup_primary_action }

    init {
        orientation = VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        setBackgroundColor(color(R.color.setup_background))
        val content = CappedColumn(context, dp(640)).apply {
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        val contentFrame = FrameLayout(context).apply {
            addView(content, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        }
        val scroll = ScrollView(context).apply {
            id = R.id.setup_scroll
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(contentFrame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))

        // The dashboard profile card's blue header, rounded cards, font, and real brand asset.
        val intro = column().apply {
            background = shape(color(R.color.setup_surface), 12, color(R.color.setup_border))
            clipToOutline = true
            elevation = dp(1).toFloat()
        }
        val brand = row().apply {
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(color(R.color.setup_gradient_start), color(R.color.setup_gradient_end))).apply {
                val radius = dp(12).toFloat()
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
        }
        val title = text(20f, 700).apply { text = "دسترسی‌های اپ"; setTextColor(Color.WHITE); ViewCompat.setAccessibilityHeading(this, true) }
        brand.addView(title, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        val logo = ImageView(context).apply {
            setImageResource(R.drawable.faipco_brand)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(5), dp(5), dp(5), dp(5))
            background = shape(Color.WHITE, 12)
            contentDescription = "فواد الیاف"
        }
        brand.addView(logo, LayoutParams(dp(48), dp(48)).apply { marginStart = dp(12) })
        intro.addView(brand, matchWrap())
        val introBody = column().apply { setPadding(dp(16), dp(14), dp(16), dp(14)) }
        introBody.addView(summaryView, matchWrap())
        space(introBody, 4)
        introBody.addView(explanationView, matchWrap())
        intro.addView(introBody, matchWrap())
        content.addView(intro, matchWrap())
        content.addView(warningView, matchWrap().apply { topMargin = dp(12) })
        content.addView(accountGroup, matchWrap())

        requiredGroup.addView(heading("دسترسی‌های لازم"), matchWrap().apply { topMargin = dp(20); bottomMargin = dp(10) })
        requiredGroup.addView(requiredList, matchWrap())
        content.addView(requiredGroup, matchWrap())

        optionalToggle.setOnClickListener { optionalExpanded = !optionalExpanded; updateExpansion() }
        optionalGroup.addView(optionalToggle, matchWrap().apply { topMargin = dp(16) })
        optionalGroup.addView(text(12f, tint = R.color.setup_muted).apply {
            text = "این موارد برای امکانات تکمیلی‌اند و مانع ورود به پرتال نیستند."
            setPadding(dp(2), dp(8), dp(2), dp(8))
        }, matchWrap())
        optionalGroup.addView(optionalList, matchWrap())
        content.addView(optionalGroup, matchWrap())
        content.addView(disclosure, matchWrap())

        addView(View(context).apply { setBackgroundColor(color(R.color.setup_border)) }, LayoutParams(LayoutParams.MATCH_PARENT, dp(1)))
        val footer = CappedColumn(context, dp(640)).apply { setPadding(dp(16), dp(10), dp(16), dp(12)) }
        footerView.gravity = Gravity.CENTER
        footer.addView(footerView, matchWrap().apply { bottomMargin = dp(6) })
        mainButton.setOnClickListener { onContinue() }
        footer.addView(mainButton, matchWrap())
        addView(FrameLayout(context).apply {
            setBackgroundColor(color(R.color.setup_surface))
            addView(footer, FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }, matchWrap())
    }

    fun render(state: SetupScreenState) {
        summaryView.text = state.summary
        explanationView.text = state.explanation
        mainButton.text = state.primaryLabel
        footerView.text = state.footer
        footerView.visibility = if (state.footer.isBlank()) GONE else VISIBLE
        warningView.text = state.warning.orEmpty()
        warningView.visibility = if (state.warning.isNullOrBlank()) GONE else VISIBLE
        disclosure.visibility = if (state.locationDisclosure) VISIBLE else GONE

        val nextStructure = listOfNotNull(state.account?.let { it.key to false }) + state.rows.map { it.key to it.required }
        if (nextStructure != structure) {
            structure = nextStructure
            rowViews.clear()
            accountGroup.removeAllViews()
            requiredList.removeAllViews()
            optionalList.removeAllViews()
            state.account?.let { model ->
                accountGroup.addView(heading("اتصال گوشی"), matchWrap().apply { topMargin = dp(20); bottomMargin = dp(10) })
                addRow(accountGroup, model)
            }
            for (model in state.rows) addRow(if (model.required) requiredList else optionalList, model)
        }
        state.account?.let { rowViews[it.key]?.bind(it) }
        state.rows.forEach { rowViews[it.key]?.bind(it) }
        accountGroup.visibility = if (state.account != null) VISIBLE else GONE
        requiredGroup.visibility = if (state.rows.any { it.required }) VISIBLE else GONE
        optionalGroup.visibility = if (state.rows.any { !it.required }) VISIBLE else GONE
        updateExpansion()
    }

    private fun addRow(parent: LinearLayout, model: SetupRowModel) {
        val view = PermissionRow(model)
        rowViews[model.key] = view
        parent.addView(view, matchWrap().apply { bottomMargin = dp(10) })
    }

    private fun updateExpansion() {
        optionalList.visibility = if (optionalExpanded) VISIBLE else GONE
        optionalToggle.text = if (optionalExpanded) "بستن دسترسی‌های اختیاری" else "مشاهدهٔ دسترسی‌های اختیاری"
        val arrow = ContextCompat.getDrawable(context, R.drawable.ic_setup_chevron)?.mutate()?.apply { setTint(color(R.color.setup_primary)) }
        optionalToggle.setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, arrow, null)
        optionalToggle.compoundDrawablePadding = dp(8)
        ViewCompat.setStateDescription(optionalToggle, if (optionalExpanded) "باز" else "بسته")
    }

    private inner class PermissionRow(model: SetupRowModel) : LinearLayout(context) {
        private val title = text(15f, 600)
        private val description = text(13f, tint = R.color.setup_muted)
        private val status = text(12f, 600)
        private val requirement = text(11.5f, 600)
        private val action = button()

        init {
            tag = "permission-row:${model.key}"
            orientation = VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = shape(color(R.color.setup_surface), 12, color(R.color.setup_border))
            val heading = row().apply { gravity = Gravity.TOP }
            val symbol = icon(model.icon).apply {
                background = shape(color(R.color.setup_primary_soft), 10)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            heading.addView(symbol, LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(10) })
            val titles = column()
            titles.addView(title, matchWrap())
            space(titles, 3)
            titles.addView(description, matchWrap())
            heading.addView(titles, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(heading, matchWrap())
            val states = row().apply { setPadding(0, dp(10), 0, 0); gravity = Gravity.TOP }
            requirement.setPadding(dp(9), dp(3), dp(9), dp(3))
            states.addView(requirement, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
            states.addView(status, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { gravity = Gravity.CENTER_VERTICAL })
            addView(states, matchWrap())
            action.setOnClickListener { onAction(model.key) }
            addView(action, matchWrap().apply { topMargin = dp(10) })
            bind(model)
        }

        fun bind(model: SetupRowModel) {
            title.text = model.title
            description.text = model.description
            status.text = model.status
            status.setTextColor(color(when (model.tone) {
                SetupTone.NEUTRAL -> R.color.setup_muted
                SetupTone.SUCCESS -> R.color.setup_success
                SetupTone.WARNING -> R.color.setup_warning
                SetupTone.ERROR -> R.color.setup_error
            }))
            requirement.text = model.requirementLabel
            requirement.setTextColor(color(if (model.required) R.color.setup_primary else R.color.setup_muted))
            requirement.background = shape(color(if (model.required) R.color.setup_primary_soft else R.color.setup_background), 100)
            action.text = model.actionLabel
            action.contentDescription = model.actionLabel + "، " + model.title
            action.visibility = if (model.actionable) VISIBLE else GONE
        }
    }

    private class CappedColumn(context: Context, private val maxWidth: Int) : LinearLayout(context) {
        init { orientation = VERTICAL }
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = minOf(MeasureSpec.getSize(widthMeasureSpec), maxWidth)
            super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }
}
