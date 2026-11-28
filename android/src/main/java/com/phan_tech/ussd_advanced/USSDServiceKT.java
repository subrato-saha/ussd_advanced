package com.phan_tech.ussd_advanced;

import android.accessibilityservice.AccessibilityService;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import kotlin.Unit;
import kotlin.jvm.functions.Function1;

/**
 * Accessibility service used to read and interact with Android USSD dialogs.
 */
public class USSDServiceKT extends AccessibilityService {

    private static AccessibilityEvent currentEvent;

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;

        if (currentEvent != null) {
            currentEvent.recycle();
        }
        currentEvent = AccessibilityEvent.obtain(event);

        USSDController controller = USSDController.INSTANCE;
        if (!Boolean.TRUE.equals(controller.isRunning())) return;

        String response = extractResponse(event);

        if (isLoginView(event) && notInputText(event)) {
            clickOnButton(event, 0);
            controller.stopRunning();
            controller.getCallbackInvoke().over(response);
        } else if (isProblemView(event) || isLoginView(event)) {
            clickOnButton(event, 1);
            controller.getCallbackInvoke().over(response);
        } else if (isUSSDWidget(event)) {
            if (notInputText(event)) {
                clickOnButton(event, 0);
                controller.stopRunning();
                controller.getCallbackInvoke().over(response);
            } else if (Boolean.TRUE.equals(controller.getSendType())) {
                Function1<? super AccessibilityEvent, Unit> callback = controller.getCallbackMessage();
                if (callback != null) callback.invoke(event);
            } else {
                controller.getCallbackInvoke().responseInvoke(event);
            }
        }
    }

    public static void send(String text) {
        setTextIntoField(currentEvent, text);
        clickOnButton(currentEvent, 1);
    }

    public static void send2(String text, AccessibilityEvent event) {
        setTextIntoField(event, text);
        clickOnButton(event, 1);
    }

    public static void cancel() {
        clickOnButton(currentEvent, 0);
    }

    public static void cancel2(AccessibilityEvent event) {
        clickOnButton(event, 0);
    }

    private static String extractResponse(AccessibilityEvent event) {
        List<CharSequence> texts = event.getText();
        if (texts == null || texts.isEmpty()) return "";
        List<String> response = new ArrayList<>();
        for (CharSequence value : texts) {
            if (value == null) continue;
            String text = value.toString().trim();
            if (text.isEmpty()) continue;
            String normalized = text.toLowerCase(Locale.ROOT);
            if (normalized.equals("send") || normalized.equals("cancel") || normalized.equals("ok")) {
                continue;
            }
            response.add(text);
        }
        return android.text.TextUtils.join("\n", response);
    }

    private static void setTextIntoField(AccessibilityEvent event, String data) {
        if (event == null || data == null) return;

        Bundle arguments = new Bundle();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            arguments.putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, data);
        }

        for (AccessibilityNodeInfo node : getNodes(event)) {
            CharSequence className = node.getClassName();
            if (className != null && "android.widget.EditText".contentEquals(className)) {
                boolean updated = Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                        && node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments);

                if (!updated) {
                    Context context = USSDController.INSTANCE.getContext();
                    ClipboardManager clipboard = (ClipboardManager)
                            context.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        clipboard.setPrimaryClip(ClipData.newPlainText("text", data));
                        node.performAction(AccessibilityNodeInfo.ACTION_PASTE);
                    }
                }
                return;
            }
        }
    }

    protected static boolean notInputText(AccessibilityEvent event) {
        if (event == null) return true;
        for (AccessibilityNodeInfo node : getNodes(event)) {
            CharSequence className = node.getClassName();
            if (className != null && "android.widget.EditText".contentEquals(className)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isUSSDWidget(AccessibilityEvent event) {
        if (event == null || event.getClassName() == null) return false;
        String name = event.getClassName().toString();
        return name.equals("amigo.app.AmigoAlertDialog")
                || name.equals("android.app.AlertDialog")
                || name.equals("com.android.phone.oppo.settings.LocalAlertDialog")
                || name.equals("com.zte.mifavor.widget.AlertDialog")
                || name.equals("color.support.v7.app.AlertDialog");
    }

    private static boolean isLoginView(AccessibilityEvent event) {
        return isMappedMessage(event, USSDController.KEY_LOGIN);
    }

    private static boolean isProblemView(AccessibilityEvent event) {
        return isMappedMessage(event, USSDController.KEY_ERROR);
    }

    private static boolean isMappedMessage(AccessibilityEvent event, String key) {
        if (!isUSSDWidget(event) || event.getText() == null || event.getText().isEmpty()) {
            return false;
        }
        List<String> values = USSDController.INSTANCE.getMap().get(key);
        if (values == null) return false;
        String message = event.getText().get(0).toString();
        for (String value : values) {
            if (value != null && message.toLowerCase(Locale.ROOT)
                    .contains(value.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    /**
     * index 1 means SEND. index 0 means CANCEL, or OK when the dialog has no CANCEL button.
     */
    protected static void clickOnButton(AccessibilityEvent event, int index) {
        if (event == null) return;

        List<AccessibilityNodeInfo> nodes = getNodes(event);
        String[] preferredLabels = index == 1
                ? new String[]{"send"}
                : new String[]{"cancel", "ok", "close", "dismiss"};

        for (String label : preferredLabels) {
            for (AccessibilityNodeInfo node : nodes) {
                CharSequence text = node.getText();
                if (text != null && label.equalsIgnoreCase(text.toString().trim())) {
                    if (performClick(node)) return;
                }
            }
        }

        List<AccessibilityNodeInfo> buttons = new ArrayList<>();
        for (AccessibilityNodeInfo node : nodes) {
            CharSequence className = node.getClassName();
            if (className != null
                    && className.toString().toLowerCase(Locale.ROOT).contains("button")) {
                buttons.add(node);
            }
        }
        if (buttons.size() > index && performClick(buttons.get(index))) return;

        // Last-resort fallback: use clickable nodes in visual/tree order.
        List<AccessibilityNodeInfo> clickable = new ArrayList<>();
        for (AccessibilityNodeInfo node : nodes) {
            if (node.isClickable()) clickable.add(node);
        }
        if (clickable.size() > index) performClick(clickable.get(index));
    }

    private static boolean performClick(AccessibilityNodeInfo node) {
        AccessibilityNodeInfo current = node;
        while (current != null) {
            if (current.isClickable()) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
            current = current.getParent();
        }
        return false;
    }

    private static List<AccessibilityNodeInfo> getNodes(AccessibilityEvent event) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        if (event != null && event.getSource() != null) {
            collectNodes(nodes, event.getSource());
        }
        return nodes;
    }

    private static void collectNodes(
            List<AccessibilityNodeInfo> nodes, AccessibilityNodeInfo node) {
        if (node == null) return;
        nodes.add(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            collectNodes(nodes, node.getChild(i));
        }
    }

    @Override
    public void onInterrupt() {
        // No additional action is required when Android interrupts the service.
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
    }

    @Override
    public void onDestroy() {
        if (currentEvent != null) {
            currentEvent.recycle();
            currentEvent = null;
        }
        super.onDestroy();
    }
}
