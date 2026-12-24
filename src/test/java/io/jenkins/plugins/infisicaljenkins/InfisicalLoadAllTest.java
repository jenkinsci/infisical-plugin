package io.jenkins.plugins.infisicaljenkins;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.cloudbees.plugins.credentials.CredentialsScope;
import com.cloudbees.plugins.credentials.SystemCredentialsProvider;
import hudson.AbortException;
import hudson.EnvVars;
import hudson.model.FreeStyleBuild;
import hudson.model.FreeStyleProject;
import io.jenkins.plugins.infisicaljenkins.configuration.InfisicalConfiguration;
import io.jenkins.plugins.infisicaljenkins.credentials.InfisicalUniversalAuthCredential;
import io.jenkins.plugins.infisicaljenkins.log.MaskingConsoleLogFilter;
import io.jenkins.plugins.infisicaljenkins.model.InfisicalSecret;
import io.jenkins.plugins.infisicaljenkins.model.InfisicalSecretValue;
import io.jenkins.plugins.infisicaljenkins.model.SingleSecretResponse;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.jvnet.hudson.test.JenkinsRule;

public class InfisicalLoadAllTest {

    private static final String CREDENTIAL_ID = "test-infisical-auth";

    @Rule
    public JenkinsRule jenkins = new JenkinsRule();

    private FreeStyleBuild build;
    private InfisicalConfiguration config;
    private PrintStream logger;

    @Before
    public void setUp() throws Exception {
        SystemCredentialsProvider.getInstance()
                .getCredentials()
                .add(new InfisicalUniversalAuthCredential(
                        CredentialsScope.GLOBAL, CREDENTIAL_ID, "Test Universal Auth", "client-id", "client-secret"));
        SystemCredentialsProvider.getInstance().save();

        FreeStyleProject project = jenkins.createFreeStyleProject();
        build = jenkins.buildAndAssertSuccess(project);

        config = new InfisicalConfiguration();
        config.setInfisicalCredentialId(CREDENTIAL_ID);
        config.setInfisicalProjectSlug("my-app");
        config.setInfisicalEnvironmentSlug("dev");
        config.setInfisicalUrl("https://app.infisical.com");

        logger = new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8);
    }

    @Test
    public void loadAllDefaultsToFalseAndFiltersSecretValues() throws Exception {
        InfisicalSecretValue requested = new InfisicalSecretValue("MY_SECRET");
        requested.setIsRequired(true);
        InfisicalSecret secret = new InfisicalSecret("/", true, Collections.singletonList(requested));
        assertFalse(secret.isLoadAll());

        List<SingleSecretResponse> fakeResponse = Arrays.asList(
                new SingleSecretResponse("MY_SECRET", "super-secret-value", "/", "1"),
                new SingleSecretResponse("OTHER_SECRET", "other-value", "/", "2"));

        InfisicalAccessor accessor = stubAccessor(fakeResponse, new AtomicInteger());
        Map<String, String> result =
                accessor.fetchInfisicalSecrets(build, logger, new EnvVars(), config, Collections.singletonList(secret));

        assertEquals(1, result.size());
        assertEquals("super-secret-value", result.get("MY_SECRET"));
        assertFalse(result.containsKey("OTHER_SECRET"));
    }

    @Test
    public void loadAllTrueLoadsAndMasksAllSecrets() throws Exception {
        InfisicalSecret secret = new InfisicalSecret("/", true, null);
        secret.setLoadAll(true);
        assertTrue(secret.isLoadAll());

        List<SingleSecretResponse> fakeResponse = Arrays.asList(
                new SingleSecretResponse("FIRST_KEY", "first-secret-123", "/", "1"),
                new SingleSecretResponse("SECOND_KEY", "second-secret-456", "/", "2"));

        AtomicInteger fetchCalls = new AtomicInteger();
        InfisicalAccessor accessor = stubAccessor(fakeResponse, fetchCalls);
        Map<String, String> result =
                accessor.fetchInfisicalSecrets(build, logger, new EnvVars(), config, Collections.singletonList(secret));

        assertEquals(1, fetchCalls.get());
        assertEquals(2, result.size());
        assertEquals("first-secret-123", result.get("FIRST_KEY"));
        assertEquals("second-secret-456", result.get("SECOND_KEY"));

        ByteArrayOutputStream maskedOut = new ByteArrayOutputStream();
        MaskingConsoleLogFilter filter =
                new MaskingConsoleLogFilter(StandardCharsets.UTF_8.name(), new ArrayList<>(result.values()));
        try (OutputStream decorated = filter.decorateLogger(build, maskedOut)) {
            decorated.write("leak first-secret-123 and second-secret-456\n".getBytes(StandardCharsets.UTF_8));
        }
        String output = maskedOut.toString(StandardCharsets.UTF_8);
        assertFalse(output.contains("first-secret-123"));
        assertFalse(output.contains("second-secret-456"));
    }

    @Test
    public void loadAllFalseWithNullSecretValuesReturnsEmptyWithoutNpe() throws Exception {
        InfisicalSecret secret = new InfisicalSecret("/", true, null);
        assertFalse(secret.isLoadAll());

        List<SingleSecretResponse> fakeResponse =
                Collections.singletonList(new SingleSecretResponse("MY_SECRET", "super-secret-value", "/", "1"));

        InfisicalAccessor accessor = stubAccessor(fakeResponse, new AtomicInteger());
        Map<String, String> result =
                accessor.fetchInfisicalSecrets(build, logger, new EnvVars(), config, Collections.singletonList(secret));

        assertTrue(result.isEmpty());
    }

    @Test
    public void mixedPathsWithIndividualSecretValuesAndLoadAll() throws Exception {
        InfisicalSecretValue rootKey = new InfisicalSecretValue("ROOT_SECRET");
        rootKey.setIsRequired(true);
        InfisicalSecretValue sharedKey = new InfisicalSecretValue("SHARED_KEY");
        sharedKey.setIsRequired(true);
        InfisicalSecret rootSecret = new InfisicalSecret("/", true, Arrays.asList(rootKey, sharedKey));

        InfisicalSecret demoSecret = new InfisicalSecret("/demo", false, null);
        demoSecret.setLoadAll(true);

        Map<String, List<SingleSecretResponse>> responsesByPath = new HashMap<>();
        responsesByPath.put(
                "/",
                Arrays.asList(
                        new SingleSecretResponse("ROOT_SECRET", "root-val", "/", "1"),
                        new SingleSecretResponse("SHARED_KEY", "from-root", "/", "2"),
                        new SingleSecretResponse("IGNORED_ROOT", "ignored-val", "/", "3")));
        responsesByPath.put(
                "/demo",
                Arrays.asList(
                        new SingleSecretResponse("DEMO_A", "demo-val-a", "/demo", "4"),
                        new SingleSecretResponse("DEMO_B", "demo-val-b", "/demo", "5"),
                        new SingleSecretResponse("SHARED_KEY", "from-demo", "/demo", "6")));

        List<String> requestedPaths = new ArrayList<>();
        InfisicalAccessor accessor = new InfisicalAccessor() {
            @Override
            List<SingleSecretResponse> getSecretsFromInfisical(InfisicalSecret infisicalSecret, PrintStream log) {
                requestedPaths.add(infisicalSecret.getPath());
                return responsesByPath.getOrDefault(infisicalSecret.getPath(), Collections.emptyList());
            }
        };

        Map<String, String> result = accessor.fetchInfisicalSecrets(
                build, logger, new EnvVars(), config, Arrays.asList(rootSecret, demoSecret));

        assertEquals(Arrays.asList("/", "/demo"), requestedPaths);
        assertEquals(4, result.size());
        assertEquals("root-val", result.get("ROOT_SECRET"));
        assertEquals("demo-val-a", result.get("DEMO_A"));
        assertEquals("demo-val-b", result.get("DEMO_B"));
        assertEquals("from-demo", result.get("SHARED_KEY"));
        assertFalse(result.containsKey("IGNORED_ROOT"));

        ByteArrayOutputStream maskedOut = new ByteArrayOutputStream();
        MaskingConsoleLogFilter filter =
                new MaskingConsoleLogFilter(StandardCharsets.UTF_8.name(), new ArrayList<>(result.values()));
        try (OutputStream decorated = filter.decorateLogger(build, maskedOut)) {
            decorated.write("values: root-val demo-val-a demo-val-b from-demo\n".getBytes(StandardCharsets.UTF_8));
        }
        String output = maskedOut.toString(StandardCharsets.UTF_8);
        assertFalse(output.contains("root-val"));
        assertFalse(output.contains("demo-val-a"));
        assertFalse(output.contains("demo-val-b"));
        assertFalse(output.contains("from-demo"));
    }

    @Test
    public void loadAllTrueWithSecretValuesThrowsAbortException() {
        InfisicalSecretValue value = new InfisicalSecretValue("MY_SECRET");
        InfisicalSecret secret = new InfisicalSecret("/", true, Collections.singletonList(value));
        secret.setLoadAll(true);

        AtomicInteger fetchCalls = new AtomicInteger();
        InfisicalAccessor accessor = stubAccessor(Collections.emptyList(), fetchCalls);

        AbortException ex = assertThrows(
                AbortException.class,
                () -> accessor.fetchInfisicalSecrets(
                        build, logger, new EnvVars(), config, Collections.singletonList(secret)));

        assertTrue(ex.getMessage().contains("loadAll"));
        assertTrue(ex.getMessage().contains("secretValues"));
        assertEquals(0, fetchCalls.get());
    }

    private InfisicalAccessor stubAccessor(List<SingleSecretResponse> response, AtomicInteger fetchCalls) {
        return new InfisicalAccessor() {
            @Override
            List<SingleSecretResponse> getSecretsFromInfisical(InfisicalSecret infisicalSecret, PrintStream log) {
                fetchCalls.incrementAndGet();
                return response;
            }
        };
    }
}
