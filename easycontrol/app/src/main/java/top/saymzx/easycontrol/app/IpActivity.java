package top.saymzx.easycontrol.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipDescription;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.Pair;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;

import top.saymzx.easycontrol.app.databinding.ActivityIpBinding;
import top.saymzx.easycontrol.app.databinding.UiActionRowBinding;
import top.saymzx.easycontrol.app.entity.AppData;
import top.saymzx.easycontrol.app.helper.PublicTools;
import top.saymzx.easycontrol.app.helper.ViewTools;
import top.saymzx.easycontrol.app.ui.UiCardGroup;
import top.saymzx.easycontrol.app.ui.UiSections;
import top.saymzx.easycontrol.app.ui.UiTheme;
import top.saymzx.easycontrol.app.ui.UiTopBar;

/** 本机 IP 地址页（P4 重设计：统一 UiTopBar + 分组白卡片 + 点击复制）。 */
public class IpActivity extends top.saymzx.easycontrol.app.ui.LcActivity {
  private ActivityIpBinding b;
  private UiTopBar topBar;

  @Override
  public void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    ViewTools.setLocale(this);
    UiTheme.applyActivityBars(this);
    b = ActivityIpBinding.inflate(getLayoutInflater());
    setContentView(b.getRoot());

    topBar = new UiTopBar(this);
    topBar.setBackVisible(true);
    topBar.setTitle(getString(R.string.set_other_ip));
    topBar.setSubtitle(getString(R.string.ui_ip_subtitle));
    topBar.setOnBackClickListener(v -> finish());
    b.topBarContainer.addView(topBar);

    drawUi();
    applyResponsiveLayout();
  }

  private void applyResponsiveLayout() {
    if (b == null) return;
    boolean land = top.saymzx.easycontrol.app.ui.UiScreen.isLandscape(this);
    if (topBar != null) topBar.setCompact(land);
    int screenW = getResources().getDisplayMetrics().widthPixels;
    int targetW = land ? Math.min(screenW - top.saymzx.easycontrol.app.ui.UiTheme.dp(this, 32f),
      top.saymzx.easycontrol.app.ui.UiTheme.dp(this, 680f)) : ViewGroup.LayoutParams.MATCH_PARENT;
    android.view.View parentScroll = (android.view.View) b.ipContainer.getParent();
    if (parentScroll instanceof android.widget.ScrollView) {
      top.saymzx.easycontrol.app.ui.UiScreen.applyScrollChildWidth(
        (android.widget.ScrollView) parentScroll, b.ipContainer, targetW);
    }
  }

  @Override
  public void onConfigurationChanged(android.content.res.Configuration newConfig) {
    super.onConfigurationChanged(newConfig);
    applyResponsiveLayout();
  }

  @Override
  protected void onResume() {
    super.onResume();
    ViewTools.recreateIfLocaleChanged(this);
  }

  private void drawUi() {
    b.ipContainer.removeAllViews();
    Pair<ArrayList<String>, ArrayList<String>> listPair = PublicTools.getLocalIp();
    addIpSection(getString(R.string.ui_ip_v4_label), listPair.first, R.drawable.ui_ic_wifi,
      getString(R.string.ui_ip_empty_v4));
    addIpSection(getString(R.string.ui_ip_v6_label), listPair.second, R.drawable.ui_ic_link,
      getString(R.string.ui_ip_empty_v6));
  }

  private void addIpSection(String title, ArrayList<String> ips, int iconRes, String emptyText) {
    UiCardGroup card = new UiCardGroup(this);
    UiSections.addSection(b.ipContainer, card, iconRes, title);
    if (ips == null || ips.isEmpty()) {
      TextView empty = new TextView(this);
      empty.setText(emptyText);
      empty.setTextSize(13f);
      empty.setGravity(Gravity.CENTER);
      empty.setTextColor(UiTheme.textSecondary(this));
      int p = UiTheme.dp(this, 20f);
      empty.setPadding(p, p, p, p);
      card.addRow(empty);
      return;
    }
    for (String ip : ips) {
      UiActionRowBinding row = UiActionRowBinding.inflate(getLayoutInflater(), card, false);
      row.getRoot().setBackground(UiTheme.ripple(UiTheme.surface(this), UiTheme.dp(this, 12f),
        UiTheme.color(this, R.color.ui_ripple_neutral)));
      row.iconBox.setBackground(UiTheme.round(UiTheme.primarySoft(this), UiTheme.dp(this, 10f)));
      row.icon.setImageResource(iconRes);
      row.icon.setColorFilter(UiTheme.primary(this));
      row.check.setVisibility(android.view.View.GONE);
      row.trailingSwitch.setVisibility(android.view.View.GONE);
      row.arrow.setVisibility(android.view.View.VISIBLE);
      row.arrow.setImageResource(R.drawable.ui_ic_clone);
      row.arrow.setColorFilter(UiTheme.textSecondary(this));
      row.title.setText(ip);
      row.title.setTypeface(Typeface.MONOSPACE);
      row.title.setTextSize(13.5f);
      row.title.setSingleLine(true);
      row.title.setTextColor(UiTheme.text(this));
      row.detail.setVisibility(android.view.View.VISIBLE);
      row.detail.setText(R.string.ui_ip_tap_copy);
      row.detail.setTextColor(UiTheme.textSecondary(this));
      row.getRoot().setContentDescription(getString(R.string.ui_ip_copy_desc, ip));
      row.getRoot().setOnClickListener(v -> {
        AppData.clipBoard.setPrimaryClip(ClipData.newPlainText(ClipDescription.MIMETYPE_TEXT_PLAIN, ip));
        Toast.makeText(this, R.string.toast_copy, Toast.LENGTH_SHORT).show();
      });
      card.addRow(row.getRoot());
    }
  }
}
