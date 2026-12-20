package com.rimdroid.dual;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The research tree as the game draws it: each project at its researchViewX/Y (190 x 100 game px per
 * unit, nodes of 140 x 50), lines from its prerequisites. Dragged with a finger in both directions;
 * a tap on a node chooses it. Where it was scrolled to stays while the progress updates come in.
 */
final class ResearchGraphView extends View {
    interface OnNode { void tapped(String key); }

    private static final int DONE = 0xFF2E5A3E, AVAIL = 0xFF2C323C, LOCKED = 0xFF1B1E23, CUR = 0xFF3D6FB6;

    static final class Node {
        String k, l, st; float x, y, p = -1; String[] pre;
        final RectF r = new RectF(); StaticLayout text;
    }

    private final List<Node> nodes = new ArrayList<>();
    private final Map<String, Node> byKey = new HashMap<>();
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final float unitX, unitY, nodeW, nodeH, pad;
    private final int slop;
    private final Path path = new Path();
    private float offX, offY, contentW, contentH, downX, downY, startOffX, startOffY;
    private boolean dragging, placed;
    private String tab, selected;
    private OnNode onNode;

    ResearchGraphView(Context c) {
        super(c);
        float d = c.getResources().getDisplayMetrics().density;
        float k = 0.82f * d;              // game px -> screen px
        unitX = 190 * k; unitY = 100 * k; nodeW = 140 * k; nodeH = 50 * k; pad = 16 * d;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        label.setColor(0xFFE8E8E8);
        label.setTextSize(11.5f * c.getResources().getDisplayMetrics().scaledDensity);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2.5f * d);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(1.6f * d);
        setBackgroundColor(0xFF15171B);
    }

    void setOnNode(OnNode n) { onNode = n; }

    void setData(String tab, JSONArray list, String selected) {
        if (tab != null && !tab.equals(this.tab)) placed = false;
        this.tab = tab;
        this.selected = selected;
        nodes.clear();
        byKey.clear();
        contentW = contentH = 0;
        if (list != null) for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) continue;
            Node n = new Node();
            n.k = o.optString("k"); n.l = o.optString("l"); n.st = o.optString("st");
            n.x = (float) o.optDouble("x"); n.y = (float) o.optDouble("y");
            n.p = (float) o.optDouble("p", -1);
            JSONArray pre = o.optJSONArray("pre");
            n.pre = new String[pre != null ? pre.length() : 0];
            for (int j = 0; j < n.pre.length; j++) n.pre[j] = pre.optString(j);
            float left = pad + n.x * unitX, top = pad + n.y * unitY;
            n.r.set(left, top, left + nodeW, top + nodeH);
            n.text = new StaticLayout(TextUtils.ellipsize(n.l, label, (nodeW - 8) * 2 - 20, TextUtils.TruncateAt.END),
                    label, (int) (nodeW - 10), Layout.Alignment.ALIGN_CENTER, 1f, 0f, false);
            contentW = Math.max(contentW, n.r.right + pad);
            contentH = Math.max(contentH, n.r.bottom + pad);
            nodes.add(n);
            byKey.put(n.k, n);
        }
        clamp();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        clamp();
    }

    /** First look at a tab: the current project (or the first one not done) in view. */
    private void placeOnce() {
        if (placed || getWidth() == 0 || nodes.isEmpty()) return;
        placed = true;
        Node focus = null;
        for (Node n : nodes) if ("cur".equals(n.st)) focus = n;
        if (focus == null) for (Node n : nodes) if ("avail".equals(n.st) && (focus == null || n.x < focus.x)) focus = n;
        if (focus != null) {
            offX = focus.r.centerX() - getWidth() / 3f;
            offY = focus.r.centerY() - getHeight() / 2f;
        }
        clamp();
    }

    private void clamp() {
        offX = Math.max(0, Math.min(offX, contentW - getWidth()));
        offY = Math.max(0, Math.min(offY, contentH - getHeight()));
    }

    @Override
    protected void onDraw(Canvas c) {
        placeOnce();
        c.save();
        c.translate(-offX, -offY);
        for (Node n : nodes) for (String k : n.pre) {
            Node p = byKey.get(k);
            if (p == null) continue;
            boolean done = "done".equals(p.st);
            line.setColor(done ? 0xFF6A9A78 : 0xFF4A5058);
            float x1 = p.r.right, y1 = p.r.centerY(), x2 = n.r.left, y2 = n.r.centerY(), mx = (x1 + x2) / 2;
            path.reset();
            path.moveTo(x1, y1);
            path.cubicTo(mx, y1, mx, y2, x2, y2);
            c.drawPath(path, line);
        }
        float rad = 6 * getResources().getDisplayMetrics().density;
        for (Node n : nodes) {
            int color = "done".equals(n.st) ? DONE : "cur".equals(n.st) ? CUR : "avail".equals(n.st) ? AVAIL : LOCKED;
            fill.setColor(color);
            c.drawRoundRect(n.r, rad, rad, fill);
            if (n.p > 0) {
                fill.setColor(0x553D9A5A);
                c.drawRoundRect(n.r.left, n.r.top, n.r.left + n.r.width() * Math.min(1f, n.p), n.r.bottom, rad, rad, fill);
            }
            boolean sel = n.k.equals(selected);
            stroke.setColor(sel ? 0xFFFFD54A : "avail".equals(n.st) ? 0xFF7A8796 : "cur".equals(n.st) ? 0xFF8FB8F0 : 0xFF333840);
            c.drawRoundRect(n.r, rad, rad, stroke);
            label.setAlpha("locked".equals(n.st) ? 110 : 255);
            c.save();
            c.translate(n.r.left + 5, n.r.centerY() - n.text.getHeight() / 2f);
            n.text.draw(c);
            c.restore();
        }
        c.restore();
    }

    @SuppressLint("ClickableViewAccessibility")
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX(); downY = e.getY(); startOffX = offX; startOffY = offY; dragging = false;
                getParent().requestDisallowInterceptTouchEvent(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && Math.hypot(e.getX() - downX, e.getY() - downY) > slop) dragging = true;
                if (dragging) {
                    offX = startOffX - (e.getX() - downX);
                    offY = startOffY - (e.getY() - downY);
                    clamp();
                    invalidate();
                }
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging) {
                    float x = e.getX() + offX, y = e.getY() + offY;
                    for (Node n : nodes) if (n.r.contains(x, y)) {
                        selected = n.k;
                        invalidate();
                        if (onNode != null) onNode.tapped(n.k);
                        break;
                    }
                }
                return true;
            default:
                return true;
        }
    }
}
