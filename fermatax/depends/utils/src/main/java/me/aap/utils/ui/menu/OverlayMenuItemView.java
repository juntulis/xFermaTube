package me.aap.utils.ui.menu;

import static android.util.TypedValue.COMPLEX_UNIT_PX;
import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static me.aap.utils.ui.UiUtils.ID_NULL;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.text.method.ScrollingMovementMethod;
import android.util.AttributeSet;
import android.view.View;
import android.view.View.OnClickListener;
import android.view.View.OnLongClickListener;
import android.widget.CompoundButton;
import android.widget.CompoundButton.OnCheckedChangeListener;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.appcompat.widget.AppCompatTextView;
import androidx.appcompat.widget.LinearLayoutCompat;
import androidx.core.widget.TextViewCompat;

import me.aap.utils.R;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.function.Function;
import me.aap.utils.ui.activity.ActivityDelegate;
import me.aap.utils.ui.menu.OverlayMenu.Builder;
import me.aap.utils.ui.menu.OverlayMenu.SelectionHandler;

/**
 * @author Andrey Pavlenko
 */
public class OverlayMenuItemView extends AppCompatTextView implements OverlayMenuItem, OnClickListener,
		OnLongClickListener, OnCheckedChangeListener {
	OverlayMenuView parent;
	SelectionHandler handler;
	Function<? super Builder, FutureSupplier<Void>> submenuBuilder;
	private Object data;
	private boolean isLongClick;

	OverlayMenuItemView(OverlayMenuView parent, int id, Drawable icon, CharSequence text, float scale) {
		super(parent.getContext(), null, androidx.appcompat.R.attr.popupMenuStyle);
		this.parent = parent;
		setId(id);

		Context ctx = parent.getContext();
		TypedArray ta = ctx.obtainStyledAttributes(null, R.styleable.OverlayMenuItemView,
				androidx.appcompat.R.attr.popupMenuStyle, R.style.Theme_Utils_Base_PopupMenuStyle);
		ColorStateList iconTint = ta.getColorStateList(R.styleable.OverlayMenuItemView_tint);
		int textColor = ta.getColor(R.styleable.OverlayMenuItemView_android_textColor, Color.BLACK);
		int textAppearance = ta.getResourceId(R.styleable.OverlayMenuItemView_android_textAppearance,
				androidx.appcompat.R.attr.textAppearanceListItem);
		int padding = (int) ta.getDimension(R.styleable.OverlayMenuItemView_itemPadding, 5);
		ta.recycle();
		init(icon, iconTint, text, textColor, textAppearance, padding, scale);
		if (parent.isXfCar()) xfApplyCarStyle(icon);
	}

	// xFermaTube: automobilio meniu (dizainas „A“).
	private XfCarMenuStyle.Row xfRow;
	private Drawable xfIcon;
	private Drawable xfLeft;
	private boolean xfChecked;
	private boolean xfChoice;

	private boolean isXfCar() {
		return xfRow != null;
	}

	private void xfApplyCarStyle(Drawable icon) {
		Context ctx = getContext();
		xfRow = new XfCarMenuStyle.Row(ctx, parent.xfAccent);
		xfIcon = icon;
		setBackground(xfRow);
		setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17);
		setTextColor(XfCarMenuStyle.TEXT);
		TextViewCompat.setCompoundDrawableTintList(this, null);
		setMovementMethod(null); // be slinkimo – kad veiktų „…“; null išjungia paspaudimus, todėl grąžinam
		setFocusable(true);
		setClickable(true);
		setLongClickable(true);
		setSingleLine(true);
		setEllipsize(android.text.TextUtils.TruncateAt.END);
		setGravity(android.view.Gravity.CENTER_VERTICAL | android.view.Gravity.START);
		setMinHeight(XfCarMenuStyle.px(ctx, 50));
		setPadding(XfCarMenuStyle.px(ctx, 16), XfCarMenuStyle.px(ctx, 6),
				XfCarMenuStyle.px(ctx, 14), XfCarMenuStyle.px(ctx, 6));
		setCompoundDrawablePadding(XfCarMenuStyle.px(ctx, 14));
		xfLeft = (icon == null) ? null : XfCarMenuStyle.iconSquare(ctx, icon);
		setCompoundDrawables(xfLeft, null, null, null);
	}

	private void xfSetRight(Drawable right) {
		setCompoundDrawables(xfLeft, null, right, null);
	}

	@Override
	public OverlayMenuItem setXfJump(boolean next) {
		if (!isXfCar() || (parent.builder == null)) return this;
		Context ctx = getContext();
		android.widget.LinearLayout row = parent.builder.xfJumpRow();
		if (getParent() instanceof android.view.ViewGroup g) g.removeView(this);
		android.widget.LinearLayout.LayoutParams lp =
				new android.widget.LinearLayout.LayoutParams(0, XfCarMenuStyle.px(ctx, 50), 1F);
		int m = XfCarMenuStyle.px(ctx, 4);
		lp.setMargins(m, 0, m, 0);
		if (next) row.addView(this, lp);
		else row.addView(this, 0, lp);

		setBackground(XfCarMenuStyle.buttonBackground(ctx, true));
		setGravity(android.view.Gravity.CENTER);
		// Konstruktorius nustato TEXT_ALIGNMENT_VIEW_START, o jis užgožia gravity: turinys liktų kairėje
		setTextAlignment(TEXT_ALIGNMENT_CENTER);
		setMinHeight(0);
		setPadding(XfCarMenuStyle.px(ctx, 6), 0, XfCarMenuStyle.px(ctx, 6), 0);
		setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
		setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
		setCompoundDrawables(null, null, null, null);
		// Antraštėje jau parašyta „Chapters“: „Previous chapter“ → „Previous“ – kitaip netelpa
		// į pusę panelės, nukerpamas ir atrodo necentruotas
		CharSequence title = getText();
		String t = title.toString().trim();
		int sp = t.indexOf(' ');
		if (sp > 0) title = t.substring(0, sp);
		setEllipsize(null);
		// Viena eilutė be horizontalaus slinkimo: su setSingleLine tekstas su CENTER prilimpa kairėn
		setSingleLine(false);
		setMaxLines(1);
		setHorizontallyScrolling(false);
		if (xfIcon != null) {
			Drawable i = XfCarMenuStyle.tinted(ctx, xfIcon, XfCarMenuStyle.TEXT, 22);
			android.text.SpannableStringBuilder s = new android.text.SpannableStringBuilder();
			if (!next) {
				s.append(" ", new XfCapCenterSpan(i), 0);
				s.append("  ").append(title);
			} else {
				s.append(title).append("  ");
				s.append(" ", new XfCapCenterSpan(i), 0);
			}
			setText(s);
		} else {
			setText(title);
		}
		return this;
	}

	/** Ikona per didžiųjų raidžių vidurį (ALIGN_CENTER centruoja pagal visą eilutę – ikona aukščiau). */
	private static final class XfCapCenterSpan extends android.text.style.ImageSpan {
		XfCapCenterSpan(Drawable d) {
			super(d);
		}

		/** Material ikonos (skip_previous / skip_next) piešinys užima vidurinę 24 vienetų pusę: kraštai permatomi. */
		private int inset() {
			return getDrawable().getBounds().width() / 4;
		}

		// Eilutės aukščio nekeičiam (ImageSpan jį padidina, ir tekstas nusileidžia žemiau mygtuko vidurio),
		// o plotis – tik matoma ikonos dalis, kad turinys būtų centruotas pagal tai, kas matosi
		@Override
		public int getSize(@NonNull android.graphics.Paint paint, CharSequence text, int start, int end,
											 android.graphics.Paint.FontMetricsInt fm) {
			return getDrawable().getBounds().width() - 2 * inset();
		}

		@Override
		public void draw(@NonNull android.graphics.Canvas canvas, CharSequence text, int start, int end,
										 float x, int top, int y, int bottom, @NonNull android.graphics.Paint paint) {
			Drawable d = getDrawable();
			android.graphics.Rect cap = new android.graphics.Rect();
			paint.getTextBounds("H", 0, 1, cap);
			float cy = y + cap.top / 2F; // cap.top < 0: virš bazinės linijos
			canvas.save();
			canvas.translate(x - inset(), cy - d.getBounds().height() / 2F);
			d.draw(canvas);
			canvas.restore();
		}
	}

	@Override
	public OverlayMenuItem setXfChapter(CharSequence time, float progress) {
		if (!isXfCar()) {
			setText(time + "  " + getText());
			return this;
		}
		// Laiką piešia eilutės fonas (ne span'as): „…“ nukirpimas su ReplacementSpan rodo „OBJ“.
		Context ctx = getContext();
		int col = XfCarMenuStyle.px(ctx, 62);
		int left = getPaddingLeft();
		xfRow.time = time.toString();
		xfRow.timeColor = xfChecked ? parent.xfAccent : XfCarMenuStyle.MUTED;
		xfRow.timeRight = left + col;
		xfRow.timeSize = getTextSize() * 0.92F;
		xfSetRight(null);
		setMinHeight(XfCarMenuStyle.px(ctx, 52));
		int bottom = getPaddingBottom();
		if (xfChecked && (progress >= 0F)) {
			xfRow.progress = progress;
			xfRow.progressStart = col + XfCarMenuStyle.dp(ctx, 14);
			bottom = XfCarMenuStyle.px(ctx, 12);
		}
		setPadding(left + col + XfCarMenuStyle.px(ctx, 14), getPaddingTop(), getPaddingRight(), bottom);
		xfRow.invalidateSelf();
		return this;
	}

	@Override
	protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
		super.onLayout(changed, left, top, right, bottom);
		if ((xfRow != null) && (xfRow.time != null)) {
			xfRow.baseline = getBaseline();
			xfRow.invalidateSelf();
		}
	}

	@SuppressLint("InlinedApi")
	public OverlayMenuItemView(Context ctx, AttributeSet attrs) {
		super(ctx, attrs, androidx.appcompat.R.attr.popupMenuStyle);

		TypedArray ta = ctx.obtainStyledAttributes(attrs, R.styleable.OverlayMenuItemView,
				androidx.appcompat.R.attr.popupMenuStyle, R.style.Theme_Utils_Base_PopupMenuStyle);
		ColorStateList iconTint = ta.getColorStateList(R.styleable.OverlayMenuItemView_tint);
		Drawable icon = ta.getDrawable(R.styleable.OverlayMenuItemView_icon);
		CharSequence text = ta.getText(R.styleable.OverlayMenuItemView_text);
		int textColor = ta.getColor(R.styleable.OverlayMenuItemView_android_textColor, Color.BLACK);
		int textAppearance = ta.getResourceId(R.styleable.OverlayMenuItemView_android_textAppearance,
				androidx.appcompat.R.attr.textAppearanceListItem);
		int padding = (int) ta.getDimension(R.styleable.OverlayMenuItemView_itemPadding, 5);
		int submenu = ta.getResourceId(R.styleable.OverlayMenuItemView_submenu, ID_NULL);
		ta.recycle();

		init(icon, iconTint, text, textColor, textAppearance, padding, 1F);

		if (submenu != ID_NULL) {
			setSubmenu(submenu);
		} else if (submenu == R.layout.dynamic) {
			setRightIcon(R.drawable.chevron_right);
		}
	}

	private void init(Drawable icon, ColorStateList iconTint, CharSequence text,
										int textColor, int textAppearance, int padding, float scale) {
		LinearLayoutCompat.LayoutParams lp = new LinearLayoutCompat.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
		setLayoutParams(lp);
		setText(text);
		setTextAppearance(textAppearance);
		setTextColor(textColor);
		TextViewCompat.setCompoundDrawableTintList(this, iconTint);

		setCompoundDrawablePadding(padding);
		setPadding(padding, padding, padding, padding);
		setSingleLine(true);
		setVisibility(VISIBLE);
		setTextDirection(TEXT_DIRECTION_LOCALE);
		setTextAlignment(TEXT_ALIGNMENT_VIEW_START);

		setFocusable(true);
		setOnClickListener(this);
		setOnLongClickListener(this);
		ActivityDelegate a = ActivityDelegate.get(getContext());
		if (a != null && a.isGlassTheme()) {
			setTextColor(a.getGlassTextPrimary());
			Drawable highlight = a.getGlassItemHighlightDrawable(getContext());
			if (highlight != null) {
				setBackground(highlight);
			} else {
				setBackgroundResource(R.drawable.focusable_shape_transparent);
			}
			if (iconTint == null) {
				TextViewCompat.setCompoundDrawableTintList(this, ColorStateList.valueOf(a.getGlassActionColor()));
			}
		} else {
			setBackgroundResource(R.drawable.focusable_shape_transparent);
		}
		setMovementMethod(new ScrollingMovementMethod());

		if (scale != 1F) {
			TypedArray ta = getContext().obtainStyledAttributes(textAppearance, new int[]{android.R.attr.textSize});
			setTextSize(COMPLEX_UNIT_PX, ta.getDimensionPixelSize(0, 0) * scale);
			ta.recycle();

			if (icon != null) {
				icon.setBounds(0, 0, (int) (icon.getIntrinsicWidth() * scale),
						(int) (icon.getIntrinsicHeight() * scale));
				setCompoundDrawables(icon, null, null, null);
			}
		} else if (icon != null) {
			setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null);
		}
	}

	public int getItemId() {
		return getId();
	}

	public OverlayMenuView getMenu() {
		return parent;
	}

	@Override
	public boolean isLongClick() {
		return isLongClick;
	}

	public CharSequence getTitle() {
		return getText();
	}

	@Override
	public OverlayMenuItem setTitle(@StringRes int title) {
		Context ctx = getContext();
		try {
			ctx = ActivityDelegate.get(ctx).getLocalizedContext(ctx);
		} catch (RuntimeException ignore) {
		}
		setText(ctx.getString(title));
		return this;
	}

	public OverlayMenuItem setTitle(CharSequence title) {
		setText(title);
		return this;
	}

	@SuppressWarnings("unchecked")
	@Override
	public <T> T getData() {
		return (T) data;
	}

	@Override
	public <T> OverlayMenuItem setData(T data) {
		this.data = data;
		return this;
	}

	@Override
	public OverlayMenuItem setChecked(boolean checked, boolean selectChecked) {
		if (isXfCar()) {
			// Pasirinkimų sąraše (kokybė, subtitrai…) – paryškinta eilutė su ✓, kitur – jungiklis.
			xfChecked = checked;
			xfChoice = selectChecked;
			Context ctx = getContext();
			if (selectChecked) {
				xfRow.current = checked;
				xfRow.invalidateSelf();
				setTextColor(checked ? parent.xfAccent : XfCarMenuStyle.TEXT);
				Drawable ok = checked ? AppCompatResources.getDrawable(ctx, R.drawable.check) : null;
				xfSetRight((ok == null) ? null : XfCarMenuStyle.tinted(ctx, ok, parent.xfAccent, 24));
			} else {
				xfSetRight(XfCarMenuStyle.toggle(ctx, checked, parent.xfAccent));
			}
			if (selectChecked && checked && (parent.builder != null)) parent.builder.setSelectedItem(this);
			return this;
		}
		setRightIcon(checked ? R.drawable.check_box : R.drawable.check_box_blank);
		if (selectChecked && checked && (parent.builder != null)) parent.builder.setSelectedItem(this);
		return this;
	}

	public OverlayMenuItem setVisible(boolean visible) {
		setVisibility(visible ? VISIBLE : GONE);
		return this;
	}

	@Override
	public OverlayMenuItem setMultiLine(boolean multiLine) {
		setSingleLine(!multiLine);
		return this;
	}

	@Override
	public void onClick(View v) {
		getMenu().menuItemSelected(this);
	}

	@Override
	public OverlayMenuItem setHandler(SelectionHandler handler) {
		this.handler = handler;
		return this;
	}

	public OverlayMenuItem setFutureSubmenu(Function<? super Builder, FutureSupplier<Void>> builder) {
		submenuBuilder = builder;
		setRightIcon(R.drawable.chevron_right);
		return this;
	}

	@Override
	public boolean onLongClick(View v) {
		isLongClick = true;
		getMenu().menuItemSelected(this);
		isLongClick = false;
		return true;
	}

	@Override
	public void onCheckedChanged(CompoundButton v, boolean isChecked) {
		onClick(v);
	}

	private void setRightIcon(@DrawableRes int icon) {
		if (isXfCar()) {
			Drawable r = (icon == ID_NULL) ? null : AppCompatResources.getDrawable(getContext(), icon);
			xfSetRight((r == null) ? null : XfCarMenuStyle.tinted(getContext(), r, XfCarMenuStyle.MUTED, 24));
			return;
		}
		Drawable[] d = getCompoundDrawables();
		d[2] = (icon == ID_NULL) ? null : AppCompatResources.getDrawable(getContext(), icon);
		setCompoundDrawablesWithIntrinsicBounds(d[0], d[1], d[2], d[3]);
	}

	@Override
	public void setSelected(boolean selected) {
		super.setSelected(selected);
		if (isXfCar()) {
			setTextColor((selected || (xfChoice && xfChecked)) ? parent.xfAccent : XfCarMenuStyle.TEXT);
			return;
		}
		ActivityDelegate a = ActivityDelegate.get(getContext());
		if (a != null && a.isGlassTheme()) {
			setTextColor(selected ? a.getGlassActionColor() : a.getGlassTextPrimary());
		}
	}
}
