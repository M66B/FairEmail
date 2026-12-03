package eu.faircode.email;

/*
    This file is part of FairEmail.

    FairEmail is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    FairEmail is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
    General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with FairEmail.  If not, see <http://www.gnu.org/licenses/>.

    Copyright 2018-2026 by Marcel Bokhorst (M66B)
*/

import android.content.Context;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

public class SearchOverlayLayout extends FrameLayout {
    private View input;
    private View suggestions;
    private Runnable onOutsideTouch;

    public SearchOverlayLayout(@NonNull Context context) {
        super(context);
    }

    public SearchOverlayLayout(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
    }

    public SearchOverlayLayout(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
    }

    public void setOutsideTouchHandler(View input, View suggestions, Runnable handler) {
        this.input = input;
        this.suggestions = suggestions;
        this.onOutsideTouch = handler;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN &&
                suggestions != null && suggestions.getVisibility() == VISIBLE &&
                onOutsideTouch != null &&
                !containsScreenPoint(suggestions, event) &&
                !containsScreenPoint(input, event))
            onOutsideTouch.run();
        return super.dispatchTouchEvent(event);
    }

    private boolean containsScreenPoint(View view, MotionEvent event) {
        if (view == null || !view.isShown())
            return false;

        int[] location = new int[2];
        view.getLocationOnScreen(location);
        float x = event.getRawX();
        float y = event.getRawY();
        return (x >= location[0] && x < location[0] + view.getWidth() &&
                y >= location[1] && y < location[1] + view.getHeight());
    }
}
