package me.aap.utils.ui.menu;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;
import static java.util.Objects.requireNonNull;
import static me.aap.utils.R.styleable.OverlayMenuView_android_colorBackground;
import static me.aap.utils.R.styleable.OverlayMenuView_colorPrimarySurface;
import static me.aap.utils.ui.UiUtils.toPx;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ScrollView;

import androidx.annotation.ColorInt;
import androidx.annotation.LayoutRes;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.LinearLayoutCompat;

import com.google.android.material.textview.MaterialTextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import me.aap.utils.R;
import me.aap.utils.async.FutureSupplier;
import me.aap.utils.function.Function;
import me.aap.utils.ui.activity.ActivityDelegate;

/**
 * @author Andrey Pavlenko
 */
public class OverlayMenuView extends ScrollView implements OverlayMenu {
	@ColorInt
	private final int headerColor;

	@Nullable
	MenuBuilder builder;

	public OverlayMenuView(Context ctx, AttributeSet attrs) {
		super(ctx, attrs, androidx.appcompat.R.attr.popupMenuStyle);

		TypedArray ta = ctx.obtainStyledAttributes(attrs, R.styleable.OverlayMenuView,
				androidx.appcompat.R.attr.popupMenuStyle,
				R.style.Theme_Utils_Base_PopupMenuStyle);
		headerColor = ta.getColor(OverlayMenuView_colorPrimarySurface, Color.TRANSPARENT);
		ActivityDelegate a = ActivityDelegate.get(ctx);
		if (a != null && a.isGlassTheme()) {
			Drawable glassCard = a.getGlassDialogDrawable(ctx, 16f);
			if (glassCard == null) glassCard = a.getGlassCardDrawable(ctx, 16f);
			if (glassCard != null) {
				setBackground(glassCard);
			} else {
				setBackgroundColor(ta.getColor(OverlayMenuView_android_colorBackground, Color.TRANSPARENT));
			}
		} else {
			setBackgroundColor(ta.getColor(OverlayMenuView_android_colorBackground, Color.TRANSPARENT));
		}
		ta.recycle();
	}

	/** xFermaTube: akcento spalva automobilio meniu stiliui; 0 – įprastas meniu. */
	@ColorInt
	int xfAccent;
	@Nullable
	private CharSequence xfRootTitle;
	@Nullable
	private Drawable xfOrigBackground;
	private int xfOrigWidth, xfOrigHeight;
	private boolean xfOrigConstrained;

	/**
	 * xFermaTube: automobilyje meniu – panelė dešinėje per visą aukštį (dizainas „A“).
	 *
	 * @param accent    akcento spalva; 0 – grąžinti įprastą meniu
	 * @param rootTitle pagrindinio meniu antraštė (jei meniu pats jos nenustato)
	 */
	public void setXfCarStyle(@ColorInt int accent, @Nullable CharSequence rootTitle) {
		setXfCarStyle(accent, rootTitle, false);
	}

	/** Automobilio meniu akcento spalva; 0 – ne automobilio stilius. */
	public int getXfCarAccent() {
		return xfAccent;
	}

	/** @param left panelė kairėje ekrano pusėje (pvz. skyriai – jų mygtukas juostos kairėje) */
	public void setXfCarStyle(@ColorInt int accent, @Nullable CharSequence rootTitle, boolean left) {
		xfRootTitle = rootTitle;
		if (accent == xfAccent) {
			if (accent != 0) xfSetSide(left);
			return;
		}
		boolean wasCar = xfAccent != 0;
		xfAccent = accent;
		ViewGroup.LayoutParams lp = getLayoutParams();
		if (accent != 0) {
			if (!wasCar) {
				xfOrigBackground = getBackground();
				if (lp != null) {
					xfOrigWidth = lp.width;
					xfOrigHeight = lp.height;
				}
				if (lp instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams clp) {
					xfOrigSide = new int[]{clp.startToStart, clp.startToEnd, clp.endToEnd, clp.endToStart};
				}
			}
			setBackground(XfCarMenuStyle.panelBackground(getContext()));
			setFillViewport(true);
			if (lp != null) {
				lp.width = xfWidth(left);
				if (lp instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams clp) {
					// Per visą aukštį (iki juostos), net jei sąrašas trumpas.
					xfOrigConstrained = clp.constrainedHeight;
					clp.constrainedHeight = false;
					clp.matchConstraintDefaultHeight =
							androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.MATCH_CONSTRAINT_SPREAD;
					clp.height = 0;
					clp.validate();
				}
				setLayoutParams(lp);
			}
			xfSetSide(left);
		} else {
			setBackground(xfOrigBackground);
			setFillViewport(false);
			if (lp != null) {
				lp.width = xfOrigWidth;
				lp.height = xfOrigHeight;
				if (lp instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams clp) {
					clp.constrainedHeight = xfOrigConstrained;
					xfApplySide(clp, false);
					clp.validate();
				}
				setLayoutParams(lp);
			}
		}
	}

	private int[] xfOrigSide;

	/** Panelės plotis: skyriams 20dp platesnė (ilgi pavadinimai), kitiems meniu – 380dp. */
	private int xfWidth(boolean left) {
		View p = (View) getParent();
		int w = XfCarMenuStyle.px(getContext(), left ? 400 : 380);
		if ((p != null) && (p.getWidth() > 0)) w = Math.min(w, (int) (p.getWidth() * (left ? 0.48F : 0.45F)));
		return w;
	}

	private void xfSetSide(boolean left) {
		if (!(getLayoutParams() instanceof androidx.constraintlayout.widget.ConstraintLayout.LayoutParams clp)) return;
		clp.width = xfWidth(left);
		xfApplySide(clp, left);
		clp.validate();
		setLayoutParams(clp);
	}

	private void xfApplySide(androidx.constraintlayout.widget.ConstraintLayout.LayoutParams clp, boolean left) {
		int[] o = xfOrigSide;
		if (o == null) return;
		if (left) {
			clp.startToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.PARENT_ID;
			clp.startToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET;
			clp.endToEnd = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET;
			clp.endToStart = androidx.constraintlayout.widget.ConstraintLayout.LayoutParams.UNSET;
		} else {
			clp.startToStart = o[0];
			clp.startToEnd = o[1];
			clp.endToEnd = o[2];
			clp.endToStart = o[3];
		}
	}

	boolean isXfCar() {
		return xfAccent != 0;
	}

	@Nullable
	private View xfHeader() {
		MenuBuilder b = builder;
		if ((b == null) || (b.view == null) || (b.view.getChildCount() == 0)) return null;
		View v = b.view.getChildAt(0);
		return (v.getId() == R.id.overlay_menu_title) ? v : null;
	}

	@Override
	protected void onScrollChanged(int l, int t, int oldl, int oldt) {
		super.onScrollChanged(l, t, oldl, oldt);
		// Antraštė (su ✕ ir ⏮ ⏭) lieka viršuje slenkant ilgą sąrašą.
		if (!isXfCar()) return;
		View h = xfHeader();
		if (h != null) h.setTranslationY(t);
	}

	@Override
	protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
		int d = super.computeScrollDeltaToGetChildRectOnScreen(rect);
		if (!isXfCar()) return d;
		View h = xfHeader();
		if (h == null) return d;
		int top = getScrollY() + d + h.getHeight();
		if (rect.top < top) d -= (top - rect.top);
		return d;
	}

	@Override
	public void showFuture(Function<? super Builder, FutureSupplier<Void>> consumer) {
		hide();
		MenuBuilder b = new MenuBuilder(consumer, null);
		b.focus = ActivityDelegate.get(getContext()).getCurrentFocus();
		showMenu(b);
	}

	private void showMenu(MenuBuilder builder) {
		ActivityDelegate a = ActivityDelegate.get(getContext());
		a.setActiveMenu(this);
		this.builder = builder;
		if (isXfCar()) {
			scrollTo(0, 0);
			if ((builder.title == null) && (xfRootTitle != null)) builder.setTitle(xfRootTitle);
		} else if (a.isGlassTheme()) {
			Drawable glassCard = a.getGlassDialogDrawable(getContext(), 16f);
			if (glassCard == null) glassCard = a.getGlassCardDrawable(getContext(), 16f);
			if (glassCard != null) {
				setBackground(glassCard);
			}
		}
		setVisibility(VISIBLE);

		ViewGroup g = builder.view;
		builder.consumer.apply(builder).main().onSuccess(ignore -> {
			int count = g.getChildCount();
			if (count == 0) return;

			List<View> items = new ArrayList<>(count);

			for (int i = 0; i < count; i++) {
				View c = g.getChildAt(i);
				if (c.getId() == R.id.overlay_menu_title) continue;
				if (XfCarMenuStyle.GROUP_TAG.equals(c.getTag())) continue;
				if (!(c instanceof OverlayMenuItemView)) return;
				if (c.getVisibility() != VISIBLE) continue;
				items.add(c);
			}

			int size = items.size();
			if (size == 0) return;

			View focus = items.get(0);
			int firstId = focus.getId();
			int lastId = items.get(size - 1).getId();

			for (int i = 0; i < size; i++) {
				View c = items.get(i);
				int downId = (i == (size - 1)) ? firstId : items.get(i + 1).getId();
				c.setNextFocusDownId(downId);
				c.setNextFocusForwardId(downId);
				c.setNextFocusUpId((i == 0) ? lastId : items.get(i - 1).getId());
				c.setNextFocusLeftId(firstId);
				c.setNextFocusRightId(lastId);

				if (c == builder.selectedItem) {
					focus = c;
					focus.setSelected(true);
				}
			}

			focus.requestFocus();
			invalidate();
		});
	}

	@Override
	public void hide() {
		if (builder == null) return;

		ActivityDelegate a = ActivityDelegate.get(getContext());
		CloseHandler ch = builder.closeHandler;
		View f = builder.focus;
		builder.cleanUp();
		builder = null;
		setVisibility(GONE);
		a.setActiveMenu(null);
		if (ch != null) ch.menuClosed(this);
		if (f != null) f.requestFocus();
	}

	@Override
	public boolean back() {
		if (builder == null) return false;

		MenuBuilder b = builder.parent;
		if (b == null) return false;

		int parentItemId = builder.parentItemId;
		CloseHandler ch = builder.closeHandler;
		if (ch != null) ch.menuClosed(this);
		builder.cleanUp();
		b.init();
		if (b.title != null) b.setTitle(b.title);
		showMenu(b);

		if (parentItemId != NO_ID) {
			View f = findViewById(parentItemId);
			if (f != null) f.requestFocus();
		}

		return true;
	}

	@Override
	public OverlayMenuItem findItem(int id) {
		return super.findViewById(id);
	}

	@Override
	public List<OverlayMenuItem> getItems() {
		if ((builder == null) || (builder.view == null)) return Collections.emptyList();
		int count = builder.view.getChildCount();
		List<OverlayMenuItem> items = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			View c = builder.view.getChildAt(i);
			if (c instanceof OverlayMenuItem) items.add((OverlayMenuItem) c);
		}
		return items;
	}

	@Override
	public View findFocus() {
		for (var i : getItems()) {
			if (i instanceof View v && v.isFocused()) return v;
		}
		return focusSearch(FOCUS_DOWN);
	}

	@Override
	public View focusSearch(int direction) {
		List<OverlayMenuItem> items = getItems();
		for (int i = 0, n = items.size(); i < n; i++) {
			OverlayMenuItem item = items.get(i);
			if ((item instanceof View v) && v.isFocused()) {
				int nextIdx;
				if (direction == FOCUS_DOWN) nextIdx = (i < n - 1) ? i + 1 : 0;
				else nextIdx = (i > 0) ? i - 1 : n - 1;
				OverlayMenuItem next = items.get(nextIdx);
				if (next instanceof View nv) return nv;
			}
		}
		for (int i = 0, n = items.size(); i < n; i++) {
			OverlayMenuItem item = items.get(i);
			if (item instanceof View v) return v;
		}
		return null;
	}

	void menuItemSelected(OverlayMenuItemView item) {
		if (item.submenuBuilder == null) {
			SelectionHandler handler = item.handler;
			if (handler == null) handler = requireNonNull(builder).selectionHandler;
			hide();
			if (handler != null) handler.menuItemSelected(item);
		} else {
			MenuBuilder builder = requireNonNull(this.builder);
			builder.cleanUp();
			MenuBuilder b = new MenuBuilder(item.submenuBuilder, builder);
			b.setParentItem(item);
			showMenu(b);
		}
	}

	final class MenuBuilder implements Builder {
		final Function<? super Builder, FutureSupplier<Void>> consumer;
		final MenuBuilder parent;
		final float scale;
		ViewGroup view;
		SelectionHandler selectionHandler;
		CloseHandler closeHandler;
		OverlayMenuItemView selectedItem;
		View focus;
		String title;
		int parentItemId = NO_ID;

		MenuBuilder(Function<? super Builder, FutureSupplier<Void>> consumer, MenuBuilder parent) {
			this.consumer = consumer;
			this.parent = parent;
			scale = ActivityDelegate.get(getContext()).getTextIconSize();
			init();
		}

		void init() {
			LinearLayoutCompat view = new LinearLayoutCompat(getContext());
			view.setOrientation(LinearLayoutCompat.VERTICAL);
			view.setLayoutParams(new FrameLayout.LayoutParams(isXfCar() ? MATCH_PARENT : WRAP_CONTENT,
					WRAP_CONTENT));
			view.setPadding(0, 0, 0, 0);
			addView(view);
			this.view = view;
			xfTitle = null;
			xfBadge = null;
			xfJumps = null;
		}

		void cleanUp() {
			if (view == null) return;
			removeView(view);
			view = null;
			selectionHandler = null;
			closeHandler = null;
			selectedItem = null;
		}

		void setParentItem(OverlayMenuItemView item) {
			parentItemId = item.getItemId();
			setTitle(item.getTitle());
		}

		@Override
		public OverlayMenuView getMenu() {
			return OverlayMenuView.this;
		}

		@Override
		public OverlayMenuItem addItem(int id, Drawable icon, CharSequence title) {
			OverlayMenuItemView i = new OverlayMenuItemView(OverlayMenuView.this, id, icon, title,
					scale);
			view.addView(i);
			return i;
		}

		@Override
		public OverlayMenuItem addItem(int id, Drawable icon, CharSequence title, int relativeToId,
																	 boolean after) {
			OverlayMenuItemView i = (OverlayMenuItemView) findItem(relativeToId);
			if (i == null) return addItem(id, icon, title);

			int idx = view.indexOfChild(i);
			if (after) idx++;

			i = new OverlayMenuItemView(OverlayMenuView.this, id, icon, title, scale);
			view.addView(i, idx);
			return i;
		}

		@Override
		public Builder setSelectedItem(OverlayMenuItem item) {
			selectedItem = (OverlayMenuItemView) item;
			return this;
		}

		@Override
		public Builder setTitle(CharSequence title) {
			ViewGroup g = view;
			this.title = title.toString();
			if (isXfCar()) {
				xfHeader();
				xfTitle.setText(this.title);
				return this;
			}

			if (g.getChildCount() > 0) {
				View v = g.getChildAt(0);

				if (v.getId() == R.id.overlay_menu_title) {
					((MaterialTextView) v).setText(this.title);
					return this;
				}
			}

			Context ctx = getContext();
			MaterialTextView v = new MaterialTextView(ctx);
			LinearLayoutCompat.LayoutParams p =
					new LinearLayoutCompat.LayoutParams(MATCH_PARENT, WRAP_CONTENT);
			int padding = (int) toPx(ctx, 10);
			int elevation = (int) toPx(ctx, 5);
			v.setId(R.id.overlay_menu_title);
			v.setGravity(Gravity.CENTER);
			v.setText(this.title);
			v.setLayoutParams(p);
			v.setElevation(elevation);
			v.setTranslationZ(elevation);
			if (ActivityDelegate.get(ctx).isGlassTheme()) {
				v.setTextColor(0xFF00E5FF);
				v.setBackgroundColor(Color.TRANSPARENT);
			} else {
				v.setBackgroundColor(headerColor);
			}
			v.setPadding(0, padding, 0, padding);
			view.addView(v, 0);
			v.setVisibility(VISIBLE);
			return this;
		}

		// xFermaTube: automobilio meniu antraštė – ‹ atgal, pavadinimas, žymė, ✕; po ja ⏮ ⏭ eilutė.
		private android.widget.TextView xfTitle;
		private android.widget.TextView xfBadge;
		private android.widget.LinearLayout xfJumps;

		private void xfHeader() {
			if (xfTitle != null) return;
			Context ctx = getContext();
			android.widget.LinearLayout h = new android.widget.LinearLayout(ctx);
			h.setId(R.id.overlay_menu_title);
			h.setOrientation(android.widget.LinearLayout.VERTICAL);
			h.setBackgroundColor(XfCarMenuStyle.HEADER_BG);
			h.setTranslationZ(XfCarMenuStyle.dp(ctx, 4));
			h.setClickable(true); // paspaudimai per antraštę nepasiekia po ja paslinktų punktų
			h.setLayoutParams(new LinearLayoutCompat.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

			android.widget.LinearLayout row = new android.widget.LinearLayout(ctx);
			row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
			row.setGravity(Gravity.CENTER_VERTICAL);
			row.setPadding(XfCarMenuStyle.px(ctx, 10), 0, XfCarMenuStyle.px(ctx, 8), 0);
			row.setMinimumHeight(XfCarMenuStyle.px(ctx, 60));
			h.addView(row, new android.widget.LinearLayout.LayoutParams(MATCH_PARENT,
					XfCarMenuStyle.px(ctx, 60)));

			if (parent != null) {
				View back = xfHeaderButton(ctx, R.drawable.back, v -> back());
				row.addView(back);
			}

			xfTitle = new android.widget.TextView(ctx);
			xfTitle.setTextColor(XfCarMenuStyle.TEXT);
			xfTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20);
			xfTitle.setTypeface(android.graphics.Typeface.create("sans-serif-medium",
					android.graphics.Typeface.NORMAL));
			xfTitle.setSingleLine(true);
			xfTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
			android.widget.LinearLayout.LayoutParams tp =
					new android.widget.LinearLayout.LayoutParams(0, WRAP_CONTENT, 1F);
			tp.setMarginStart(XfCarMenuStyle.px(ctx, (parent != null) ? 10 : 8));
			row.addView(xfTitle, tp);

			xfBadge = new android.widget.TextView(ctx);
			xfBadge.setTextColor(xfAccent);
			xfBadge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
			xfBadge.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
			xfBadge.setLetterSpacing(0.06F);
			xfBadge.setVisibility(GONE);
			android.widget.LinearLayout.LayoutParams bp =
					new android.widget.LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT);
			bp.setMarginEnd(XfCarMenuStyle.px(ctx, 12));
			row.addView(xfBadge, bp);

			row.addView(xfHeaderButton(ctx, R.drawable.close, v -> hide()));

			xfJumps = new android.widget.LinearLayout(ctx);
			xfJumps.setOrientation(android.widget.LinearLayout.HORIZONTAL);
			xfJumps.setPadding(XfCarMenuStyle.px(ctx, 12), XfCarMenuStyle.px(ctx, 2),
					XfCarMenuStyle.px(ctx, 12), XfCarMenuStyle.px(ctx, 8));
			xfJumps.setVisibility(GONE);
			h.addView(xfJumps, new android.widget.LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT));

			View line = new View(ctx);
			line.setBackgroundColor(XfCarMenuStyle.LINE);
			h.addView(line, new android.widget.LinearLayout.LayoutParams(MATCH_PARENT,
					Math.max(1, XfCarMenuStyle.px(ctx, 1))));
			view.addView(h, 0);
		}

		private View xfHeaderButton(Context ctx, int icon, View.OnClickListener click) {
			android.widget.ImageView b = new android.widget.ImageView(ctx);
			b.setImageResource(icon);
			b.setColorFilter(XfCarMenuStyle.TEXT);
			b.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
			int pad = XfCarMenuStyle.px(ctx, 10);
			b.setPadding(pad, pad, pad, pad);
			b.setBackground(XfCarMenuStyle.buttonBackground(ctx, false));
			b.setClickable(true);
			b.setOnClickListener(click);
			int s = XfCarMenuStyle.px(ctx, 46);
			b.setLayoutParams(new android.widget.LinearLayout.LayoutParams(s, s));
			return b;
		}

		/** ⏮ / ⏭ mygtukų eilutė antraštėje. */
		android.widget.LinearLayout xfJumpRow() {
			xfHeader();
			xfJumps.setVisibility(VISIBLE);
			return xfJumps;
		}

		@Override
		public Builder addXfGroup(CharSequence title) {
			if (!isXfCar()) return this;
			Context ctx = getContext();
			android.widget.TextView g = new android.widget.TextView(ctx);
			g.setTag(XfCarMenuStyle.GROUP_TAG);
			g.setText(title.toString().toUpperCase(java.util.Locale.getDefault()));
			g.setTextColor(XfCarMenuStyle.MUTED);
			g.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12);
			g.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
			g.setLetterSpacing(0.12F);
			g.setPadding(XfCarMenuStyle.px(ctx, 20), XfCarMenuStyle.px(ctx, 14),
					XfCarMenuStyle.px(ctx, 20), XfCarMenuStyle.px(ctx, 6));
			g.setLayoutParams(new LinearLayoutCompat.LayoutParams(MATCH_PARENT, WRAP_CONTENT));
			view.addView(g);
			return this;
		}

		@Override
		public Builder setXfBadge(CharSequence badge) {
			if (!isXfCar()) return this;
			xfHeader();
			xfBadge.setText(badge);
			xfBadge.setVisibility(((badge == null) || (badge.length() == 0)) ? GONE : VISIBLE);
			return this;
		}

		@Override
		public View inflate(@LayoutRes int content) {
			return inflateLayout(content);
		}

		@Override
		public Builder setView(View view) {
			initMenuItems(this.view);
			this.view.addView(view);
			return this;
		}

		private View inflateLayout(@LayoutRes int content) {
			ViewGroup g = view;
			View.inflate(getContext(), content, g);
			initMenuItems(g);
			return g;
		}

		private void initMenuItems(ViewGroup g) {
			for (int i = 0, count = g.getChildCount(); i < count; i++) {
				View c = g.getChildAt(i);
				if (c instanceof OverlayMenuItemView) {
					((OverlayMenuItemView) c).parent = OverlayMenuView.this;
				}
			}
		}

		@Override
		public Builder setSelectionHandler(SelectionHandler selectionHandler) {
			this.selectionHandler = selectionHandler;
			return this;
		}

		@Override
		public Builder setCloseHandlerHandler(CloseHandler closeHandler) {
			this.closeHandler = closeHandler;
			return this;
		}
	}
}
