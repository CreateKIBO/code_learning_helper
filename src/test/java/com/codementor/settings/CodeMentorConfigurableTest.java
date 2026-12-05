package com.codementor.settings;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.LightPlatformTestCase;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JPasswordField;
import javax.swing.JTextField;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** Regression coverage for Settings-dialog modality and asynchronous UI completion. */
public class CodeMentorConfigurableTest extends LightPlatformTestCase {

    public void testCompletionCallbackRunsWhileSettingsModalIsOpen() throws Throwable {
        Object modalEntity = new Object();
        AtomicBoolean nonModalCallback = new AtomicBoolean();
        AtomicBoolean settingsCallback = new AtomicBoolean();

        EdtTestUtil.runInEdtAndWait(() -> LaterInvocator.enterModal(modalEntity));
        try {
            ApplicationManager.getApplication().invokeLater(
                    () -> nonModalCallback.set(true), ModalityState.nonModal());
            CodeMentorConfigurable.invokeOnSettingsUi(
                    () -> settingsCallback.set(true));

            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

            assertFalse("non-modal work must wait for the dialog", nonModalCallback.get());
            assertTrue("pure Settings UI completion must run inside the dialog",
                    settingsCallback.get());
        } finally {
            EdtTestUtil.runInEdtAndWait(() -> LaterInvocator.leaveModal(modalEntity));
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        }
        assertTrue(nonModalCallback.get());
    }

    public void testSelectingPresetFillsEndpointAndModelButClearsKeyInput() throws Throwable {
        CodeMentorConfigurable configurable = new CodeMentorConfigurable();
        AtomicReference<JComponent> component = new AtomicReference<>();
        EdtTestUtil.runInEdtAndWait(() -> component.set(configurable.createComponent()));
        try {
            JComboBox<?> presetCombo = descendants(component.get(), JComboBox.class).stream()
                    .filter(combo -> combo.getItemCount() > 0
                            && combo.getItemAt(0) instanceof ModelProviderPreset)
                    .findFirst()
                    .orElseThrow();
            JPasswordField keyField = descendants(
                    component.get(), JPasswordField.class).get(0);

            EdtTestUtil.runInEdtAndWait(() -> {
                keyField.setText("temporary-key");
                presetCombo.setSelectedItem(ModelProviderPreset.DEEPSEEK_V4_FLASH);
            });

            List<JTextField> textFields = descendants(component.get(), JTextField.class);
            assertEquals(0, keyField.getPassword().length);
            assertTrue(textFields.stream().anyMatch(field ->
                    "https://api.deepseek.com".equals(field.getText())));
            assertTrue(textFields.stream().anyMatch(field ->
                    "deepseek-v4-flash".equals(field.getText())));
        } finally {
            EdtTestUtil.runInEdtAndWait(configurable::disposeUIResources);
        }
    }

    public void testAFailedKeyWriteSavesNothingAndKeepsTheTypedKey() throws Throwable {
        CodeMentorSettings settings = CodeMentorSettings.getInstance();
        String originalEndpoint = settings.getApiBaseUrl();
        String originalModel = settings.getModel();
        CodeMentorConfigurable configurable = new CodeMentorConfigurable();
        AtomicReference<JComponent> component = new AtomicReference<>();
        List<String> written = new ArrayList<>();
        AtomicBoolean passwordSafeFails = new AtomicBoolean(true);
        configurable.setApiKeyWriterForTests(key -> {
            if (passwordSafeFails.get()) throw new IllegalStateException("PasswordSafe locked");
            written.add(key);
        });
        EdtTestUtil.runInEdtAndWait(() -> {
            component.set(configurable.createComponent());
            configurable.reset();
        });
        try {
            JComboBox<?> presetCombo = descendants(component.get(), JComboBox.class).stream()
                    .filter(combo -> combo.getItemCount() > 0
                            && combo.getItemAt(0) instanceof ModelProviderPreset)
                    .findFirst()
                    .orElseThrow();
            JPasswordField keyField = descendants(component.get(), JPasswordField.class).get(0);
            ModelProviderPreset other = ModelProviderPreset.DEEPSEEK_V4_FLASH;
            EdtTestUtil.runInEdtAndWait(() -> {
                // Switch provider, then type that provider's key.
                presetCombo.setSelectedItem(other);
                keyField.setText("key-for-the-new-provider");
            });

            AtomicReference<Throwable> failure = new AtomicReference<>();
            EdtTestUtil.runInEdtAndWait(() -> {
                try {
                    configurable.apply();
                } catch (com.intellij.openapi.options.ConfigurationException expected) {
                    failure.set(expected);
                }
            });
            assertNotNull("the failure is reported", failure.get());
            assertEquals("the previous provider's endpoint stays paired with its key",
                    originalEndpoint, settings.getApiBaseUrl());
            assertEquals(originalModel, settings.getModel());
            assertEquals("the typed key is kept for a retry", "key-for-the-new-provider",
                    new String(keyField.getPassword()));
            assertTrue(written.isEmpty());

            passwordSafeFails.set(false);
            EdtTestUtil.runInEdtAndWait(configurable::apply);
            assertEquals(List.of("key-for-the-new-provider"), written);
            assertEquals("https://api.deepseek.com", settings.getApiBaseUrl().replaceAll("/chat/completions$", "")
                    .replaceAll("/$", ""));
            assertEquals("deepseek-v4-flash", settings.getModel());
            assertEquals(0, keyField.getPassword().length);
        } finally {
            settings.setApiBaseUrl(originalEndpoint);
            settings.setModel(originalModel);
            EdtTestUtil.runInEdtAndWait(configurable::disposeUIResources);
        }
    }

    private static <T extends Component> List<T> descendants(
            Component root, Class<T> type) {
        List<T> matches = new ArrayList<>();
        collectDescendants(root, type, matches);
        return matches;
    }

    private static <T extends Component> void collectDescendants(
            Component component, Class<T> type, List<T> matches) {
        if (type.isInstance(component)) matches.add(type.cast(component));
        if (!(component instanceof Container container)) return;
        for (Component child : container.getComponents()) {
            collectDescendants(child, type, matches);
        }
    }
}
