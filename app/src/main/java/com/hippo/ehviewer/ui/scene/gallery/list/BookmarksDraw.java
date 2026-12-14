package com.hippo.ehviewer.ui.scene.gallery.list;

import android.annotation.SuppressLint;
import android.content.Context;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.widget.Toolbar;

import com.hippo.ehviewer.EhApplication;
import com.hippo.ehviewer.EhDB;
import com.hippo.ehviewer.R;
import com.hippo.ehviewer.Settings;
import com.hippo.ehviewer.client.EhTagDatabase;
import com.hippo.ehviewer.dao.QuickSearch;
import com.hippo.ehviewer.util.TagTranslationUtil;
import com.hippo.scene.Announcer;
import com.hippo.lib.yorozuya.AssertUtils;
import com.hippo.lib.yorozuya.ViewUtils;

import java.util.ArrayList;
import java.util.List;

public class BookmarksDraw {

    private final Context context;
    private final LayoutInflater inflater;

    private EhTagDatabase ehTags;
    private boolean lastShowTagTranslations;
    private final List<QuickSearch> list = new ArrayList<>();
    private ArrayAdapter<QuickSearch> adapter;
    private TextView tip;
    private final EhTagDatabase.UpdateListener tagUpdateListener = db -> reloadData();

    private static final String QUICK_SEARCH_DRAW_SCROLL_Y = "QuickSearchDrawScrollY";
    private static final String QUICK_SEARCH_DRAW_SCROLL_POS = "QuickSearchDrawScrollPos";

    final private EhApplication ehApplication;

    private ListView listView;

    public BookmarksDraw(@NonNull Context context, LayoutInflater inflater, EhTagDatabase ehTags) {
        this.context = context;
        this.inflater = inflater;
        if (ehTags == null) {
            ehTags = EhTagDatabase.getInstance(context);
        }
        this.ehTags = ehTags;
        ehApplication = (EhApplication) context.getApplicationContext();
    }

    @SuppressLint("NonConstantResourceId")
    public View onCreate(GalleryListScene scene) {
        View bookmarksView = inflater.inflate(R.layout.bookmarks_draw, null, false);

        Toolbar toolbar = (Toolbar) ViewUtils.$$(bookmarksView, R.id.toolbar);
        tip = (TextView) ViewUtils.$$(bookmarksView, R.id.tip);
        listView = (ListView) ViewUtils.$$(bookmarksView, R.id.list_view);


        AssertUtils.assertNotNull(context);

        // 先用空列表，避免主线程阻塞
        list.clear();
        adapter = new ArrayAdapter<>(context, R.layout.item_simple_list, list);
        listView.setAdapter(adapter);
        EhTagDatabase.addUpdateListener(tagUpdateListener);

        reloadData();

        //快速搜索点击tag事件监听
        listView.setOnItemClickListener((parent, view1, position, id) -> {
            if (null == scene.mHelper || null == scene.mUrlBuilder) {
                return;
            }
            if (position < 0 || position >= list.size()) {
                return;
            }
            scene.mUrlBuilder.set(list.get(position));
            scene.mUrlBuilder.setPageIndex(0);
            scene.onUpdateUrlBuilder();
            scene.mHelper.refresh();
            scene.setState(GalleryListScene.STATE_NORMAL);
            scene.closeDrawer(Gravity.RIGHT);
        });
        listView.setOnScrollListener(new ScrollListener());

        tip.setText(R.string.quick_search_tip);
        tip.setVisibility(View.VISIBLE);
        listView.setVisibility(View.GONE);

        toolbar.setLogo(R.drawable.ic_baseline_bookmarks_24);
        toolbar.setTitle(R.string.quick_search);
        toolbar.inflateMenu(R.menu.drawer_gallery_list);
        toolbar.setOnMenuItemClickListener(item -> {
            int id = item.getItemId();
            switch (id) {
                case R.id.action_add:
                    if (Settings.getQuickSearchTip()) {
                        scene.showQuickSearchTipDialog(list, adapter, listView, tip);
                    } else {
                        scene.showAddQuickSearchDialog(list, adapter, listView, tip);
                    }
                    break;
                case R.id.action_settings:
                    scene.startScene(new Announcer(QuickSearchScene.class));
                    break;
            }
            return true;
        });

        toolbar.setOnClickListener(l -> {
            scene.drawPager.setCurrentItem(1);
        });

        return bookmarksView;
    }

    private void reloadData() {
        if (listView == null || adapter == null || tip == null) {
            return;
        }
        final boolean judge = Settings.getShowTagTranslations();
        lastShowTagTranslations = judge;
        if (judge) {
            ehTags = EhTagDatabase.getInstance(context);
        }
        final EhTagDatabase currentDb = ehTags;

        // 后台加载数据
        EhApplication.getExecutorService(context).execute(() -> {
            List<QuickSearch> quickSearchList = EhDB.getAllQuickSearch();
            //汉化标签
            if (judge && currentDb != null && !quickSearchList.isEmpty()) {
                for (int i = 0; i < quickSearchList.size(); i++) {
                    String name = quickSearchList.get(i).getName();
                    if (name != null && 2 == name.split(":").length) {
                        quickSearchList.get(i).setName(TagTranslationUtil.getTagCN(name.split(":"), currentDb));
                        EhDB.updateQuickSearch(quickSearchList.get(i));
                    }
                }
            } else if (!judge && !quickSearchList.isEmpty()) {
                for (int i = 0; i < quickSearchList.size(); i++) {
                    String name = quickSearchList.get(i).getName();
                    if (null != name && 1 == name.split(":").length) {
                        quickSearchList.get(i).setName(quickSearchList.get(i).getKeyword());
                        EhDB.updateQuickSearch(quickSearchList.get(i));
                    }
                }
            }

            listView.post(() -> {
                if (adapter == null) {
                    return;
                }
                list.clear();
                list.addAll(quickSearchList);
                adapter.notifyDataSetChanged();
                if (list.isEmpty()) {
                    tip.setVisibility(View.VISIBLE);
                    listView.setVisibility(View.GONE);
                } else {
                    tip.setVisibility(View.GONE);
                    listView.setVisibility(View.VISIBLE);
                    restoreScrollPosition();
                }
            });
        });
    }

    public void destroy() {
        EhTagDatabase.removeUpdateListener(tagUpdateListener);
    }

    private void restoreScrollPosition() {
        Object scrollY = ehApplication.getTempCache(QUICK_SEARCH_DRAW_SCROLL_Y);
        Object pos = ehApplication.getTempCache(QUICK_SEARCH_DRAW_SCROLL_POS);
        if (scrollY != null && pos != null && listView != null) {
            listView.setSelection((Integer) pos);
        }
    }

    public void resume() {
        boolean showTranslations = Settings.getShowTagTranslations();
        EhTagDatabase currentDb = showTranslations ? EhTagDatabase.getInstance(context) : null;
        if (lastShowTagTranslations != showTranslations || (showTranslations && currentDb != ehTags)) {
            reloadData();
        }
        restoreScrollPosition();
    }

    private class ScrollListener implements AbsListView.OnScrollListener {
        public ScrollListener() {
            super();
        }

        @Override
        public void onScrollStateChanged(AbsListView view, int scrollState) {
            View item = view.getChildAt(0);
            if (item == null) {
                return;
            }
            int firstPos = view.getFirstVisiblePosition();
            int top = item.getTop();
            int scrollY = firstPos * item.getHeight() - top;
            ehApplication.putTempCache(QUICK_SEARCH_DRAW_SCROLL_Y, scrollY);
            ehApplication.putTempCache(QUICK_SEARCH_DRAW_SCROLL_POS, firstPos);
        }

        @Override
        public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
        }
    }
}
