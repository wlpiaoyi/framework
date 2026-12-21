package org.wlpiaoyi.framework.lab.selenium;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.openqa.selenium.*;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeDriverService;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.devtools.DevTools;
import org.openqa.selenium.devtools.v158.browser.model.DownloadProgress;
import org.openqa.selenium.devtools.v158.network.Network;
import org.openqa.selenium.devtools.v158.network.model.RequestId;
import org.openqa.selenium.support.ui.WebDriverWait;
import org.wlpiaoyi.framework.utils.ValueUtils;
import org.wlpiaoyi.framework.utils.data.ReaderUtils;
import org.wlpiaoyi.framework.utils.exception.BusinessException;
import org.wlpiaoyi.framework.utils.gson.GsonBuilder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * <p><b>{@code @author:}</b>         wlpiaoyi</p>
 * <p><b>{@code @description:}</b>
 * <div style='padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
 * Selenium 浏览器封装类 <br/>
 * 支持 Chrome 浏览器，包含反检测和代理等功能
 * 主要功能：
 * 1. Chrome浏览器自动化控制
 * 2. 反检测机制（防止被网站识别为自动化程序）
 * 3. 代理设置支持（HTTP、SOCKS4、SOCKS5）
 * 4. 设备模拟（移动端/桌面端）
 * 5. 无头模式支持
 * 6. 截图功能
 * 7. Cookie管理
 * 8. 多窗口/标签页管理
 * </div>
 * </p>
 * <p><b>{@code @date:}</b>           2025/12/14 16:56</p>
 * <p><b>{@code @version:}</b>       1.0</p>
 * <hr/>
 */
@Slf4j
@Getter
public class Browser {

    // ============ 常量定义 ============

    /** 默认超时时间（毫秒） */
    public static final long DEFAULT_TIMEOUT_MS = 30000;

    /** 默认用户代理（模拟真实浏览器） */
    public static final String DEFAULT_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36";

    /** 默认语言设置 */
    public static final String DEFAULT_LANGUAGE = "zh-CN";

    /** Selenium 配置目录 */
    public static final String CONFIG_PATH = System.getProperty("user.dir") + "/fw_config/selenium";

    /** 类加载时从 config.json 读入的应用配置（不可变） */
    public static final Map<String, Object> APP_CONFIG = Collections.unmodifiableMap(loadAppConfig());

    /**
     * 读取 fw_config/selenium/config.json，类加载时调用一次
     */
    private static Map<String, Object> loadAppConfig() {
        String path = CONFIG_PATH + "/config.json";
        try {
            File file = new File(path);
            if (!file.exists()) {
                log.warn("Browser.loadAppConfig. 配置不存在:{}", path);
                return new HashMap<>();
            }
            String text = ReaderUtils.loadString(path, null);
            if (ValueUtils.isBlank(text)) {
                log.warn("Browser.loadAppConfig. 配置为空:{}", path);
                return new HashMap<>();
            }
            Map<String, Object> config = GsonBuilder.gsonDefault().fromJson(text, Map.class);
            if (config == null) {
                return new HashMap<>();
            }
            log.info("Browser.loadAppConfig. 已加载:{} {}", path, config);
            return new HashMap<>(config);
        } catch (Exception e) {
            log.warn("Browser.loadAppConfig error. path:{}", path, e);
            return new HashMap<>();
        }
    }

    /** 读取整型配置，缺失或非法时返回 defaultValue */
    public static int getAppConfigInt(String key, int defaultValue) {
        Object raw = APP_CONFIG.get(key);
        if (raw == null) {
            return defaultValue;
        }
        try {
            int value = raw instanceof Number ? ((Number) raw).intValue() : Integer.parseInt(raw.toString().trim());
            return value > 0 ? value : defaultValue;
        } catch (Exception e) {
            log.warn("Browser.getAppConfigInt. key:{} 非法，使用默认值:{}", key, defaultValue, e);
            return defaultValue;
        }
    }

    /** 读取布尔配置，支持 true/false 和 "true"/"false"，缺失或非法时返回 defaultValue */
    public static boolean getAppConfigBoolean(String key, boolean defaultValue) {
        Object raw = APP_CONFIG.get(key);
        if (raw instanceof Boolean b) {
            return b;
        }
        if (raw != null) {
            String text = raw.toString().trim();
            if ("true".equalsIgnoreCase(text)) {
                return true;
            }
            if ("false".equalsIgnoreCase(text)) {
                return false;
            }
            log.warn("Browser.getAppConfigBoolean. key:{} 非法值:{}，使用默认值:{}", key, raw, defaultValue);
        }
        return defaultValue;
    }

    // ============ 实例变量 ============

    /** Selenium WebDriver 实例 */
    private WebDriver driver;

    /** 浏览器窗口尺寸 */
    private Dimension dimension;

    /** 额外的浏览器能力配置 */
    private final Map<String, String> capabilities = new HashMap<>();

    // ============ 配置参数 ============

    /** 页面加载和脚本执行的超时时间（毫秒） */
    private long timeoutMs = DEFAULT_TIMEOUT_MS;

    /** 是否启用无头模式（不显示浏览器界面） */
    private boolean headless = false;

    /** 是否加载图片 */
    private boolean loadImages = true;

    /** 是否启用反检测模式 */
    private boolean stealthMode = true;

    /** 是否禁用自动化标志（防止被检测为自动化程序） */
    private boolean disableAutomationFlag = true;

    /** 是否启用代理 */
    private boolean enableProxy = false;

    // ============ 路径配置 ============

    /** Chrome浏览器可执行文件路径 */
    private String binaryPath;

    /** Chrome用户数据目录路径（用于保存cookies、历史记录等） */
    private String userDataPath;

    /** ChromeDriver可执行文件路径 */
    private String driverPath;

    // ============ 网络配置 ============

    /** 代理服务器地址（格式：host:port） */
    private String proxyServer;

    /** 代理类型：http、socks4、socks5 */
    private String proxyType = "http";

    // ============ 设备模拟 ============

    /** 设备名称（用于移动端设备模拟） */
    private String deviceName;

    /** 自定义设备模拟配置 */
    private Map<String, Object> mobileEmulation;

    // ============ 语言和用户代理 ============

    /** 浏览器语言设置 */
    private String language = DEFAULT_LANGUAGE;

    /** 自定义用户代理字符串 */
    private String userAgent = DEFAULT_USER_AGENT;

    // ============ 状态变量 ============

    /** 当前页面的URL */
    private String currentUrl;

    /** WebDriver等待对象（用于显式等待） */
    private WebDriverWait wait;

    // ============ DevTools 下载 / 网络监听 ============

    /** 本次导出下载完成时，Chrome 回传的文件路径 */
    @Getter(AccessLevel.NONE)
    private final LinkedBlockingQueue<String> downloadedFilePaths = new LinkedBlockingQueue<>();

    /** 只收录 beginCaptureWebApi 之后发出的匹配请求 */
    @Getter(AccessLevel.NONE)
    private volatile boolean captureWebApi = false;

    /** 网络监听匹配的 URL 前缀 */
    @Getter(AccessLevel.NONE)
    private String captureUrlPrefix = "";

    @Getter(AccessLevel.NONE)
    private final Set<String> webApiRequestIds = ConcurrentHashMap.newKeySet();

    /** 请求结束后的 requestId，再由业务线程去取响应体，避免在事件回调里发 CDP 命令 */
    @Getter(AccessLevel.NONE)
    private final LinkedBlockingQueue<String> finishedWebApiIds = new LinkedBlockingQueue<>();

    /** 下载和接口共用这一次 DevTools 监听 */
    @Getter(AccessLevel.NONE)
    private boolean browserListenerReady = false;

    /** 外部 DevTools 事件回调 */
    @Getter(AccessLevel.NONE)
    private final List<DevToolsListener> devToolsListeners = new CopyOnWriteArrayList<>();

    /**
     * DevTools 事件回调。全部为 default 空实现，外部按需覆盖。
     */
    public interface DevToolsListener {
        /** 下载即将开始 */
        default void onDownloadWillBegin(String suggestedFilename) {}

        /** 下载完成，返回本地文件路径 */
        default void onDownloadCompleted(String filePath) {}

        /** 下载取消 */
        default void onDownloadCanceled(String guid) {}

        /** 匹配 URL 前缀的请求发出 */
        default void onRequestWillBeSent(String requestId, String method, String url,
                                         String query, String postData, Object headers) {}

        /** 匹配请求的响应头到达 */
        default void onResponseReceived(String requestId, String url, Number status, Object headers) {}

        /** 匹配请求加载完成（此时才可安全读取响应体） */
        default void onLoadingFinished(String requestId) {}

        /** 匹配请求加载失败 */
        default void onLoadingFailed(String requestId, String errorText) {}

        /** 业务线程读取到的响应体 */
        default void onResponseBody(String requestId, String body) {}
    }

    public void addDevToolsListener(DevToolsListener listener) {
        if (listener != null) {
            this.devToolsListeners.add(listener);
        }
    }

    public void removeDevToolsListener(DevToolsListener listener) {
        this.devToolsListeners.remove(listener);
    }

    private void notifyDevToolsListeners(Consumer<DevToolsListener> action) {
        for (DevToolsListener listener : this.devToolsListeners) {
            try {
                action.accept(listener);
            } catch (Exception e) {
                log.warn("Browser.DevToolsListener callback error", e);
            }
        }
    }

    // ============ 核心方法 ============

    /**
     * 构建 ChromeOptions 配置对象
     * 该方法整合所有配置参数，创建并配置 ChromeOptions 实例
     *
     * @return 配置完成的 ChromeOptions 实例
     */
    private ChromeOptions buildChromeOptions() {
        ChromeOptions options = new ChromeOptions();

        // 基本参数
        addBasicArguments(options);

        // 反检测参数
        if (stealthMode) {
            addStealthModeArguments(options);
        }

        // 性能优化参数
        addPerformanceArguments(options);

        // 代理设置
        if (enableProxy && ValueUtils.isNotBlank(proxyServer)) {
            addProxyArguments(options);
        }

        // 用户数据目录（用于持久化cookies和设置）
        if (ValueUtils.isNotBlank(userDataPath)) {
            options.addArguments("user-data-dir=" + userDataPath);
        }

        // 设备模拟
        if (ValueUtils.isNotBlank(deviceName)) {
            Map<String, String> mobileEmulation = new HashMap<>();
            mobileEmulation.put("deviceName", deviceName);
            options.setExperimentalOption("mobileEmulation", mobileEmulation);
        } else if (this.mobileEmulation != null && !this.mobileEmulation.isEmpty()) {
            options.setExperimentalOption("mobileEmulation", this.mobileEmulation);
        }

        // 指定Chrome浏览器可执行文件路径
        if (ValueUtils.isNotBlank(binaryPath)) {
            options.setBinary(binaryPath);
        }

        // 实验性选项
        addExperimentalOptions(options);
        return options;
    }

    /**
     * 获取所有窗口句柄，如果列表为空则浏览器已关闭
     */
    public boolean isClosed() {
        try {
            if(this.driver == null){
                return true;
            }
            Set<String> windowHandles = this.driver.getWindowHandles();
            return windowHandles.isEmpty();
        } catch (Exception e) {
            return true;
        }
    }

    /**
     * 添加基本浏览器参数
     * 这些参数是Chrome浏览器启动时的命令行参数
     *
     * @param options ChromeOptions对象
     */
    private void addBasicArguments(ChromeOptions options) {
        options.addArguments(
                "--no-sandbox",                   // 禁用沙盒模式（在Docker等环境中需要）
                "--disable-popup-blocking",       // 禁用弹出窗口阻止
                "--disable-gpu",                  // 禁用GPU加速（在无头模式下建议禁用）
                "--disable-extensions",           // 禁用扩展程序
                "--no-default-browser-check",     // 不检查默认浏览器
                "--disable-web-security",         // 禁用同源策略（用于测试）
                "--allow-running-insecure-content", // 允许运行不安全内容
                "--disable-notifications",        // 禁用通知
                "--disable-infobars",             // 禁用信息栏（如"Chrome正受到自动测试软件控制"）
                "--disable-bundled-ppapi-flash",  // 禁用内置Flash
                "--disable-dev-shm-usage",        // 避免使用/dev/shm内存不足的问题（在Docker中常见）
                "--lang=" + language,             // 设置浏览器语言
                "--user-agent=" + userAgent       // 设置用户代理
        );

        // 无头模式
        if (headless) {
            // Chrome 112+ 推荐使用新的无头模式，渲染更稳定
            options.addArguments("--headless=new");
        }
    }

    /**
     * 添加反检测相关参数
     * 这些参数有助于避免被网站识别为自动化程序
     *
     * @param options ChromeOptions对象
     */
    private void addStealthModeArguments(ChromeOptions options) {
        options.addArguments(
                // 禁用自动化控制特征（关键的反检测参数）
                "--disable-blink-features=AutomationControlled",
                // 禁用WebRTC IP泄漏保护（减少浏览器指纹特征）
                "--disable-features=WebRtcHideLocalIpsWithMdns"
        );

        // 隐藏自动化特征
        if (disableAutomationFlag) {
            // 1. 禁用GPU黑名单
            options.addArguments("--ignore-gpu-blacklist");
            options.addArguments("--enable-webgl-draft-extensions");
            options.addArguments("--enable-webgl-image-chromium");

            // 2. 设置GPU供应商伪装（Chrome 91+）
            options.addArguments("--use-gl=desktop");
            options.addArguments("--use-angle=gl");
            options.addArguments("--enable-features=Vulkan");

            // 3. 禁用GPU沙箱
            options.addArguments("--disable-gpu-sandbox");
            options.addArguments("--gpu-no-context-lost");

            // 4. 设置GPU信息伪装
            options.addArguments("--gpu-vendor-id=0x10de");  // NVIDIA
            options.addArguments("--gpu-device-id=0x2204");  // RTX 3080
            options.addArguments("--gpu-driver-version=27.21.14.7000");

            // 5. 禁用GPU相关日志
            options.addArguments("--disable-logging");
            options.addArguments("--disable-gpu-watchdog");
            options.addArguments("--disable-software-rasterizer");

            // 6. 启用硬件加速
            options.addArguments("--enable-hardware-overlays");
            options.addArguments("--enable-gpu-rasterization");
            options.addArguments("--enable-zero-copy");

            // 7. 设置WebGL参数
            options.addArguments("--webgl-antialiasing-mode=msaa");
            options.addArguments("--webgl-sample-count=4");

            // 8. 禁用自动化标志
            options.setExperimentalOption("excludeSwitches",
                    Arrays.asList("enable-automation", "enable-logging"));
            options.setExperimentalOption("useAutomationExtension", false);
        }

    }

    /**
     * 添加性能优化相关参数
     * 这些参数可以提升浏览器性能和减少资源消耗
     *
     * @param options ChromeOptions对象
     */
    private void addPerformanceArguments(ChromeOptions options) {
        Map<String, Object> prefs = new HashMap<>();

        // 不加载图片时，设置内容类型为阻止
        if (!loadImages) {
            prefs.put("profile.managed_default_content_settings.images", 2);      // 2表示阻止
            prefs.put("profile.managed_default_content_settings.stylesheets", 2); // CSS
            prefs.put("profile.managed_default_content_settings.plugins", 2);     // 插件
            prefs.put("profile.managed_default_content_settings.popups", 2);      // 弹出窗口
            prefs.put("profile.managed_default_content_settings.geolocation", 2); // 地理位置
            prefs.put("profile.managed_default_content_settings.notifications", 2); // 通知
        }

        // 禁用保存密码提示
        prefs.put("credentials_enable_service", false);
        prefs.put("profile.password_manager_enabled", false);

//        // 禁用内置PDF查看器，直接下载PDF文件
//        prefs.put("plugins.always_open_pdf_externally", true);

        // 如果有偏好设置，添加到选项
        if (!prefs.isEmpty()) {
            options.setExperimentalOption("prefs", prefs);
        }
    }

    /**
     * 添加代理相关参数
     * 支持HTTP、SOCKS4、SOCKS5代理
     *
     * @param options ChromeOptions对象
     */
    private void addProxyArguments(ChromeOptions options) {
        String proxyArg;
        switch (proxyType.toLowerCase()) {
            case "socks4":
                proxyArg = "socks4://" + proxyServer;
                break;
            case "socks5":
                proxyArg = "socks5://" + proxyServer;
                break;
            case "http":
            default:
                proxyArg = "http://" + proxyServer;
                break;
        }
        options.addArguments("--proxy-server=" + proxyArg);
    }

    /**
     * 添加实验性选项
     * 这些是通过setExperimentalOption设置的选项
     *
     * @param options ChromeOptions对象
     */
    private void addExperimentalOptions(ChromeOptions options) {
        Map<String, Object> experimentalOptions = new HashMap<>();

        // 禁用密码保存提示（已在press中设置，这里为了兼容性保留）
        experimentalOptions.put("credentials_enable_service", false);
        experimentalOptions.put("profile.password_manager_enabled", false);

        // 添加其他自定义的实验性选项
        for (Map.Entry<String, String> entry : capabilities.entrySet()) {
            experimentalOptions.put(entry.getKey(), entry.getValue());
        }

        // 添加排除switches的实验性选项
        if (!experimentalOptions.isEmpty()) {
            options.setExperimentalOption("excludeSwitches",
                    Collections.singletonList("enable-automation"));
        }
    }

    /**
     * 创建 ChromeDriver 服务
     * 配置ChromeDriver的启动参数和服务选项
     *
     * @return 配置完成的ChromeDriverService实例
     */
    private ChromeDriverService createChromeDriverService() {
        ChromeDriverService.Builder builder = new ChromeDriverService.Builder();

        // 指定ChromeDriver可执行文件路径
        if (ValueUtils.isBlank(driverPath)) {
            throw new BusinessException("请指定ChromeDriver可执行文件路径");
        }
        {
            File driverFile = new File(driverPath);
            if (!driverFile.exists()) {
                throw new BusinessException("ChromeDriver可执行文件不存在");
            }
            builder.usingDriverExecutable(driverFile);
        }

        // 静默模式，减少控制台输出
        builder.withSilent(true);

        return builder.build();
    }

    /**
     * 初始化浏览器实例
     * 这是核心的初始化方法，会创建WebDriver实例并进行基础配置
     *
     * @throws BusinessException 如果初始化失败
     */
    public void init() {
        try {
            // 1. 构建Chrome选项
            ChromeOptions options = buildChromeOptions();
//            ChromeOptions options = new ChromeOptions();
            // 2. 创建ChromeDriver服务
            if(ValueUtils.isBlank(this.driverPath)){
                ChromeDriverService driverService = ChromeDriverService.createDefaultService();
                this.driver = new ChromeDriver(driverService,options);
            }else {
                ChromeDriverService driverService = new ChromeDriverService.Builder()
                        .usingDriverExecutable(new File(this.driverPath))
                        .usingAnyFreePort().build();
                this.driver = new ChromeDriver(driverService,options);
            }
            // 4. 设置窗口大小
            if (dimension != null) {
                driver.manage().window().setSize(dimension);
            } else {
                driver.manage().window().maximize(); // 默认最大化窗口
            }

            // 5. 设置各种超时
            driver.manage().timeouts()
                    .pageLoadTimeout(Duration.ofMillis(timeoutMs))  // 页面加载超时
                    .scriptTimeout(Duration.ofMillis(timeoutMs))    // 脚本执行超时
                    .implicitlyWait(Duration.ofMillis(timeoutMs));  // 隐式等待超时
            // 6. 创建WebDriverWait实例（用于显式等待）
            this.wait = new WebDriverWait(driver, Duration.ofSeconds(60));
            log.info("Browser initialized successfully");

            // 添加一个shutdown hook
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                log.info("检测到程序即将关闭...");
                log.warn("browser start quit");
                this.quit();
                log.warn("browser quit success");
            }));

        } catch (Exception e) {
            log.error("Failed to initialize browser", e);
            throw new BusinessException("Failed to initialize browser", e);
        }
    }

    /**
     * 应用反检测JavaScript脚本
     * 通过执行JavaScript来修改浏览器的navigator属性，避免被检测为自动化程序
     */
    private void applyAntiDetectionScripts() {
        try {
            // 使用文本块定义JavaScript反检测脚本
            String script = """
                // 移除navigator.webdriver属性（自动化程序的关键标志）
                Object.defineProperty(navigator, 'webdriver', {
                    get: () => undefined
                });
                
                // 修改语言属性，使其更像真实浏览器
                Object.defineProperty(navigator, 'languages', {
                    get: () => ['%s', 'en-US', 'en']
                });
                
                // 修改插件属性，避免插件数量为0（自动化程序的典型特征）
                Object.defineProperty(navigator, 'plugins', {
                    get: () => [1, 2, 3, 4, 5]
                });
                
                // 修改chrome属性，避免chrome.runtime不存在
                window.chrome = {
                    runtime: {},
                    loadTimes: function() {},
                    csi: function() {},
                    app: {}
                };
                """.formatted(language);

            // 执行JavaScript脚本
            JavascriptExecutor js = (JavascriptExecutor) driver;
            js.executeScript(script);

        } catch (Exception e) {
            log.warn("Failed to apply anti-detection scripts", e);
        }
    }

    /**
     * 导航到指定URL
     *
     * @param url 要访问的URL地址
     * @throws BusinessException 如果浏览器未初始化或导航失败
     */
    public void navigateTo(String url) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized. Call init() first.");
        }

        try {
            driver.get(url);
            this.currentUrl = url;
            log.debug("Navigated to: {}", url);
        } catch (Exception e) {
            log.error("Failed to navigate to: {}", url, e);
            throw new BusinessException("Failed to navigate to URL: " + url, e);
        }
    }

    /**
     * 在当前窗口打开新链接
     * 使用JavaScript修改当前窗口的location.href
     *
     * @param link 要打开的链接
     * @throws BusinessException 如果浏览器未初始化或操作失败
     */
    public void openLinkInCurrentWindow(String link) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }

        try {
            JavascriptExecutor executor = (JavascriptExecutor) driver;
            executor.executeScript("window.location.href = arguments[0]", link);
            this.currentUrl = link;
            log.debug("Opened link in current window: {}", link);
        } catch (Exception e) {
            log.error("Failed to open link in current window: {}", link, e);
            throw new BusinessException("Failed to open link: " + link, e);
        }
    }

    /**
     * 在新标签页打开链接
     * 使用JavaScript的window.open方法
     *
     * @param link 要打开的链接
     * @throws BusinessException 如果浏览器未初始化或操作失败
     */
    public void openLinkInNewTab(String link) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }

        try {
            JavascriptExecutor executor = (JavascriptExecutor) driver;
            executor.executeScript("window.open(arguments[0], '_blank')", link);
            log.debug("Opened link in new tab: {}", link);
        } catch (Exception e) {
            log.error("Failed to open link in new tab: {}", link, e);
            throw new BusinessException("Failed to open link in new tab: " + link, e);
        }
    }

    /**
     * 执行JavaScript脚本
     *
     * @param script 要执行的JavaScript代码
     * @param args 传递给脚本的参数
     * @return 脚本执行结果的返回值
     * @throws BusinessException 如果浏览器未初始化或执行失败
     */
    public Object executeScript(String script, Object... args) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }

        try {
            JavascriptExecutor executor = (JavascriptExecutor) driver;
            return executor.executeScript(script, args);
        } catch (Exception e) {
            log.error("Failed to execute script", e);
            throw new BusinessException("Failed to execute script", e);
        }
    }

    /**
     * 等待元素出现
     * 使用显式等待等待指定定位器的元素出现在DOM中
     *
     * @param locator 元素定位器
     * @return 找到的WebElement
     * @throws BusinessException 如果WebDriverWait未初始化
     */
    public WebElement waitForElement(By locator) {
        if (wait == null) {
            throw new BusinessException("WebDriverWait not initialized");
        }

        return wait.until(d -> d.findElement(locator));
    }

    /**
     * 等待元素可点击
     * 等待元素不仅存在，而且可见并可点击
     *
     * @param locator 元素定位器
     * @return 可点击的WebElement
     * @throws BusinessException 如果WebDriverWait未初始化
     */
    public WebElement waitForElementClickable(By locator) {
        if (wait == null) {
            throw new BusinessException("WebDriverWait not initialized");
        }

        return wait.until(d -> {
            WebElement element = d.findElement(locator);
            // 检查元素是否可见且可用
            return (element != null && element.isDisplayed() && element.isEnabled()) ? element : null;
        });
    }

    /**
     * 获取所有窗口句柄
     * 用于多窗口/多标签页管理
     *
     * @return 所有窗口句柄的集合
     * @throws BusinessException 如果浏览器未初始化
     */
    public Set<String> getWindowHandles() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        return driver.getWindowHandles();
    }

    /**
     * 切换到指定窗口
     *
     * @param windowHandle 目标窗口的句柄
     * @throws BusinessException 如果浏览器未初始化
     */
    public void switchToWindow(String windowHandle) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        driver.switchTo().window(windowHandle);
    }

    /**
     * 获取当前窗口句柄
     *
     * @return 当前窗口句柄
     * @throws BusinessException 如果浏览器未初始化
     */
    public String getCurrentWindowHandle() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        return driver.getWindowHandle();
    }

    /**
     * 关闭当前窗口
     *
     * @throws BusinessException 如果浏览器未初始化
     */
    public void closeCurrentWindow() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        driver.close();
    }

    /**
     * 截取屏幕截图
     *
     * @return 截图数据的字节数组
     * @throws BusinessException 如果浏览器未初始化或截图失败
     */
    public byte[] takeScreenshot() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }

        try {
            TakesScreenshot ts = (TakesScreenshot) driver;
            return ts.getScreenshotAs(OutputType.BYTES);
        } catch (Exception e) {
            log.error("Failed to take screenshot", e);
            throw new BusinessException("Failed to take screenshot", e);
        }
    }

    // ============ Cookie管理 ============

    /**
     * 设置Cookies
     * 先清除所有现有cookies，然后添加新的cookies
     *
     * @param cookies 要设置的Cookie集合
     * @throws BusinessException 如果浏览器未初始化
     */
    public void setCookies(Set<Cookie> cookies) {
        if (cookies == null || cookies.isEmpty()) {
            log.info("没有cookies需要设置");
            return;
        }

        // 过滤无效的cookies
        Set<Cookie> validCookies = cookies.stream()
                .filter(this::isValidCookie)
                .collect(Collectors.toSet());

        if (validCookies.size() != cookies.size()) {
            log.warn("过滤了 {} 个无效的cookie", cookies.size() - validCookies.size());
        }

        setAllCookies(validCookies);
    }

    /**
     * 通过 CDP Network.setCookie 写入 Cookie，无需先打开目标页。
     * 用 url 推导域名/路径，适合启动前注入登录态。
     *
     * @param url     目标站点 URL（用于推导 domain），如 https://sc.122.gov.cn/...
     * @param cookies 要写入的 Cookie
     */
    public void setCookiesByCdp(String url, Set<Cookie> cookies) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        if (ValueUtils.isBlank(url)) {
            throw new BusinessException("CDP setCookies 需要目标 url");
        }
        if (cookies == null || cookies.isEmpty()) {
            log.info("Browser.setCookiesByCdp. 没有cookies需要设置");
            return;
        }
        Set<Cookie> validCookies = cookies.stream()
                .filter(this::isValidCookie)
                .collect(Collectors.toSet());
        if (validCookies.isEmpty()) {
            log.warn("Browser.setCookiesByCdp. 无有效cookie");
            return;
        }

        ChromeDriver chromeDriver = (ChromeDriver) this.driver;
        DevTools devTools = chromeDriver.getDevTools();
        synchronized (driver) {
            try {
                devTools.createSessionIfThereIsNotOne();
                boolean secure = url.startsWith("https");
                int okCount = 0;
                for (Cookie cookie : validCookies) {
                    String value = cookie.getValue() == null ? "" : cookie.getValue();
                    Boolean ok = devTools.send(Network.setCookie(
                            cookie.getName(),
                            value,
                            Optional.of(url),
                            Optional.empty(),
                            Optional.of("/"),
                            Optional.of(secure),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty(),
                            Optional.empty()
                    ));
                    if (Boolean.TRUE.equals(ok)) {
                        okCount++;
                    } else {
                        log.warn("Browser.setCookiesByCdp. 写入失败 name:{}", cookie.getName());
                    }
                }
                log.info("Browser.setCookiesByCdp. url:{}, 成功:{}/{}", url, okCount, validCookies.size());
            } catch (Exception e) {
                log.error("Browser.setCookiesByCdp error. url:{}", url, e);
                throw new BusinessException("CDP 写入 Cookie 失败", e);
            }
        }
    }
    /**
     * 验证Cookie对象是否有效
     */
    public boolean isValidCookie(Cookie cookie) {
        if (cookie == null) {
            return false;
        }

        // 检查必需字段
        if (cookie.getName() == null || cookie.getName().isEmpty()) {
            return false;
        }

        // value可以为空，但通常应该有值
        if (cookie.getValue() == null) {
            log.debug("Cookie [{}] 的value为空", cookie.getName());
        }

        return true;
    }
    private void setAllCookies(Set<Cookie> cookies) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }

        // 同步操作，防止并发问题
        synchronized (driver) {
            driver.manage().deleteAllCookies();
            for (Cookie cookie : cookies) {
                driver.manage().addCookie(cookie);
            }
        }
    }

    /**
     * 获取所有Cookies
     *
     * @return Cookie集合
     * @throws BusinessException 如果浏览器未初始化
     */
    public Set<Cookie> getCookies() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        return driver.manage().getCookies();
    }

    /**
     * 添加单个Cookie
     *
     * @param cookie 要添加的Cookie
     * @throws BusinessException 如果浏览器未初始化
     */
    public void addCookie(Cookie cookie) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        driver.manage().addCookie(cookie);
    }

    /**
     * 删除指定名称的Cookie
     *
     * @param name Cookie名称
     * @throws BusinessException 如果浏览器未初始化
     */
    public void deleteCookie(String name) {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        driver.manage().deleteCookieNamed(name);
    }

    /**
     * 删除所有Cookies
     *
     * @throws BusinessException 如果浏览器未初始化
     */
    public void deleteAllCookies() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        driver.manage().deleteAllCookies();
    }

    // ============ 导航控制 ============

    /**
     * 刷新当前页面
     *
     * @throws BusinessException 如果浏览器未初始化
     */
    public void refresh() {
        if (driver == null) {
            throw new NullPointerException("Browser not initialized");
        }
        driver.navigate().refresh();
    }

    /**
     * 后退到上一个页面
     *
     * @throws BusinessException 如果浏览器未初始化
     */
    public void back() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        driver.navigate().back();
    }

    /**
     * 前进到下一个页面
     *
     * @throws BusinessException 如果浏览器未初始化
     */
    public void forward() {
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        driver.navigate().forward();
    }

    /**
     * 同一条 DevTools 会话里监听下载完成和指定 URL 前缀的网络响应。只注册一次。
     * 下载行为保持 default，不改下载目录。接口响应体仍由业务线程读取。
     *
     * @param urlPrefix 需要捕获的请求 URL 前缀，如 https://sc.122.gov.cn/web/api
     */
    public synchronized void listenBrowser(String urlPrefix) {
        listenBrowser(urlPrefix, null);
    }

    /**
     * @param urlPrefix 需要捕获的请求 URL 前缀
     * @param listener  可选，注册后即可接收各 DevTools 事件回调
     */
    public synchronized void listenBrowser(String urlPrefix, DevToolsListener listener) {
        addDevToolsListener(listener);
        if (this.browserListenerReady) {
            return;
        }
        if (driver == null) {
            throw new BusinessException("Browser not initialized");
        }
        this.captureUrlPrefix = urlPrefix == null ? "" : urlPrefix;
        ChromeDriver chromeDriver = (ChromeDriver) this.driver;
        DevTools devTools = chromeDriver.getDevTools();
        devTools.createSessionIfThereIsNotOne();
        devTools.send(org.openqa.selenium.devtools.v158.browser.Browser.setDownloadBehavior(
                org.openqa.selenium.devtools.v158.browser.Browser.SetDownloadBehaviorBehavior.DEFAULT,
                Optional.empty(),
                Optional.empty(),
                Optional.of(true)));
        devTools.send(Network.enable(
                Optional.of(10 * 1024 * 1024),
                Optional.of(10 * 1024 * 1024),
                Optional.empty(),
                Optional.empty(),
                Optional.empty()));
        devTools.addListener(org.openqa.selenium.devtools.v158.browser.Browser.downloadWillBegin(), begin -> {
            String suggestedFilename = begin.getSuggestedFilename();
            log.info("Browser.listen. 开始下载, 建议文件名:{}", suggestedFilename);
            notifyDevToolsListeners(l -> l.onDownloadWillBegin(suggestedFilename));
        });
        devTools.addListener(org.openqa.selenium.devtools.v158.browser.Browser.downloadProgress(), progress -> {
            if (progress.getState() == DownloadProgress.State.COMPLETED) {
                String path = progress.getFilePath().orElse("");
                log.info("Browser.listen. 本次下载完成, 路径:{}", path);
                if (!path.isEmpty()) {
                    this.downloadedFilePaths.offer(path);
                }
                notifyDevToolsListeners(l -> l.onDownloadCompleted(path));
            } else if (progress.getState() == DownloadProgress.State.CANCELED) {
                String guid = progress.getGuid();
                log.warn("Browser.listen. 本次下载已取消, guid:{}", guid);
                notifyDevToolsListeners(l -> l.onDownloadCanceled(guid));
            }
        });
        devTools.addListener(Network.requestWillBeSent(), sent -> {
            if (!this.captureWebApi) {
                return;
            }
            String url = sent.getRequest().getUrl();
            if (url == null || this.captureUrlPrefix.isEmpty() || !url.startsWith(this.captureUrlPrefix)) {
                return;
            }
            String requestId = sent.getRequestId().toString();
            this.webApiRequestIds.add(requestId);
            var request = sent.getRequest();
            String method = request.getMethod();
            String query = extractUrlQuery(url);
            String postData = request.getPostData().orElse("");
            Object headers = request.getHeaders();
            log.info("Browser.listen.request. requestId:{}, method:{}, url:{}, query:{}, postData:{}, headers:{}",
                    requestId, method, url, query, postData, headers);
            notifyDevToolsListeners(l -> l.onRequestWillBeSent(requestId, method, url, query, postData, headers));
        });
        devTools.addListener(Network.responseReceived(), received -> {
            String requestId = received.getRequestId().toString();
            if (!this.webApiRequestIds.contains(requestId)) {
                return;
            }
            var response = received.getResponse();
            String responseUrl = response.getUrl();
            Number status = response.getStatus();
            Object headers = response.getHeaders();
            log.info("Browser.listen.response. requestId:{}, url:{}, status:{}, headers:{}",
                    requestId, responseUrl, status, headers);
            notifyDevToolsListeners(l -> l.onResponseReceived(requestId, responseUrl, status, headers));
        });
        devTools.addListener(Network.loadingFinished(), finished -> {
            String requestId = finished.getRequestId().toString();
            if (this.webApiRequestIds.remove(requestId)) {
                this.finishedWebApiIds.offer(requestId);
                notifyDevToolsListeners(l -> l.onLoadingFinished(requestId));
            }
        });
        devTools.addListener(Network.loadingFailed(), failed -> {
            String requestId = failed.getRequestId().toString();
            if (this.webApiRequestIds.remove(requestId)) {
                String errorText = failed.getErrorText();
                log.warn("Browser.listen. 请求失败, requestId:{}, error:{}", requestId, errorText);
                notifyDevToolsListeners(l -> l.onLoadingFailed(requestId, errorText));
            }
        });
        this.browserListenerReady = true;
        log.info("Browser.listen. 已统一监听下载完成和 {}", this.captureUrlPrefix);
    }

    private static String extractUrlQuery(String url) {
        if (url == null) {
            return "";
        }
        int idx = url.indexOf('?');
        return idx >= 0 && idx < url.length() - 1 ? url.substring(idx + 1) : "";
    }

    /** 开始捕获匹配 URL 前缀的网络请求，并清空上次未消费的 requestId */
    public void beginCaptureWebApi() {
        this.finishedWebApiIds.clear();
        this.webApiRequestIds.clear();
        this.captureWebApi = true;
    }

    /** 停止捕获网络请求 */
    public void endCaptureWebApi() {
        this.captureWebApi = false;
    }

    /** 清空下载路径队列，准备接收下一次导出 */
    public void clearDownloadedFilePaths() {
        this.downloadedFilePaths.clear();
    }

    /**
     * 等待本次查询触发的网络响应体，最多 30 秒。
     * 响应体在业务线程读取并打日志，避免在 DevTools 事件回调里发 CDP 命令。
     */
    public String waitWebApiBody() {
        try {
            String requestId = this.finishedWebApiIds.poll(30, TimeUnit.SECONDS);
            if (requestId == null) {
                log.warn("Browser.waitWebApiBody. 30秒内未收到 {} 的返回", this.captureUrlPrefix);
                return null;
            }
            ChromeDriver chromeDriver = (ChromeDriver) this.driver;
            Network.GetResponseBodyResponse body = chromeDriver.getDevTools().send(Network.getResponseBody(new RequestId(requestId)));
            String text = body.getBody();
            if (Boolean.TRUE.equals(body.getBase64Encoded()) && text != null) {
                text = new String(Base64.getDecoder().decode(text), StandardCharsets.UTF_8);
            }
            log.info("Browser.listen.responseBody. requestId:{}, body:{}", requestId, text);

            String finalText = text;
            notifyDevToolsListeners(l -> l.onResponseBody(requestId, finalText));
            return text;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException("等待接口返回被中断");
        } catch (Exception e) {
            log.warn("Browser.waitWebApiBody. 读取响应体失败", e);
            return null;
        }
    }

    /**
     * 等待本次导出下载完成，返回 Chrome 回传的文件路径
     */
    public String waitDownloadedFilePath() {
        try {
            String path = this.downloadedFilePaths.poll(60, TimeUnit.SECONDS);
            if (path == null || path.isBlank()) {
                throw new BusinessException("未收到本次导出文件路径");
            }
            log.info("Browser.waitDownloadedFilePath. 拿到本次下载路径:{}", path);
            return path;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException("等待导出文件被中断");
        }
    }

    /**
     * 关闭浏览器
     * 释放所有资源，包括driver和wait对象
     */
    public void quit() {
        if (driver != null) {
            // 先断开 DevTools 再 quit：若先 close() 掉最后一个窗口，Chrome 退出时 CDP WebSocket 会报 Connection reset
            if (driver instanceof ChromeDriver chromeDriver) {
                try {
                    chromeDriver.maybeGetDevTools().ifPresent(devTools -> {
                        devTools.clearListeners();
                        devTools.disconnectSession();
                    });
                } catch (Exception e) {
                    log.debug("Browser.quit. 断开 DevTools 失败", e);
                }
            }
            try {
                driver.quit();
            }catch (Exception e){}
            try {
                driver = null;
                wait = null;
                this.browserListenerReady = false;
                this.captureWebApi = false;
                this.webApiRequestIds.clear();
                this.finishedWebApiIds.clear();
                this.downloadedFilePaths.clear();
                this.devToolsListeners.clear();
            } catch (Exception e) {
                log.error("Error while closing browser", e);
            }
        }else {
            log.warn("Browser already closed");
        }
    }

    // ============ 链式配置方法 ============
    // 这些方法支持链式调用，方便配置浏览器参数

    /**
     * 设置超时时间（毫秒）
     *
     * @param timeoutMs 超时时间（毫秒）
     * @return Browser实例（支持链式调用）
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setTimeoutMs(long timeoutMs) {
        if (driver != null) {
            throw new BusinessException("Cannot set timeout after driver is initialized");
        }
        this.timeoutMs = timeoutMs;
        return this;
    }

    /**
     * 设置是否启用无头模式
     *
     * @param headless true启用无头模式，false显示浏览器界面
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setHeadless(boolean headless) {
        if (driver != null) {
            throw new BusinessException("Cannot set headless mode after driver is initialized");
        }
        this.headless = headless;
        return this;
    }

    /**
     * 设置是否加载图片
     *
     * @param loadImages true加载图片，false不加载图片
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setLoadImages(boolean loadImages) {
        if (driver != null) {
            throw new BusinessException("Cannot set loadImages after driver is initialized");
        }
        this.loadImages = loadImages;
        return this;
    }

    /**
     * 设置是否启用反检测模式
     *
     * @param stealthMode true启用反检测，false禁用
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setStealthMode(boolean stealthMode) {
        if (driver != null) {
            throw new BusinessException("Cannot set stealthMode after driver is initialized");
        }
        this.stealthMode = stealthMode;
        return this;
    }

    /**
     * 设置是否禁用自动化标志
     *
     * @param disableAutomationFlag true禁用自动化标志，false不禁用
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setDisableAutomationFlag(boolean disableAutomationFlag) {
        if (driver != null) {
            throw new BusinessException("Cannot set disableAutomationFlag after driver is initialized");
        }
        this.disableAutomationFlag = disableAutomationFlag;
        return this;
    }

    /**
     * 设置Chrome浏览器可执行文件路径
     *
     * @param binaryPath Chrome可执行文件路径
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setBinaryPath(String binaryPath) {
        if (driver != null) {
            throw new BusinessException("Cannot set binaryPath after driver is initialized");
        }
        this.binaryPath = binaryPath;
        return this;
    }

    /**
     * 设置用户数据目录路径
     *
     * @param userDataPath 用户数据目录路径
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setUserDataPath(String userDataPath) {
        if (driver != null) {
            throw new BusinessException("Cannot set userDataPath after driver is initialized");
        }
        this.userDataPath = userDataPath;
        return this;
    }

    /**
     * 设置ChromeDriver可执行文件路径
     *
     * @param driverPath ChromeDriver可执行文件路径
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setDriverPath(String driverPath) {
        if (driver != null) {
            throw new BusinessException("Cannot set driverPath after driver is initialized");
        }
        this.driverPath = driverPath;
        return this;
    }

    /**
     * 设置代理服务器
     *
     * @param proxyServer 代理服务器地址（格式：host:port）
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setProxyServer(String proxyServer) {
        if (driver != null) {
            throw new BusinessException("Cannot set proxy after driver is initialized");
        }
        this.proxyServer = proxyServer;
        this.enableProxy = ValueUtils.isNotBlank(proxyServer);
        return this;
    }

    /**
     * 设置代理类型
     *
     * @param proxyType 代理类型：http、socks4、socks5
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setProxyType(String proxyType) {
        if (driver != null) {
            throw new BusinessException("Cannot set proxyType after driver is initialized");
        }
        this.proxyType = proxyType;
        return this;
    }

    /**
     * 设置设备名称（用于移动端设备模拟）
     *
     * @param deviceName 设备名称（如"iPhone X"）
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setDeviceName(String deviceName) {
        if (driver != null) {
            throw new BusinessException("Cannot set deviceName after driver is initialized");
        }
        this.deviceName = deviceName;
        return this;
    }

    /**
     * 设置自定义设备模拟配置
     *
     * @param mobileEmulation 设备模拟配置映射
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setMobileEmulation(Map<String, Object> mobileEmulation) {
        if (driver != null) {
            throw new BusinessException("Cannot set mobileEmulation after driver is initialized");
        }
        this.mobileEmulation = mobileEmulation;
        return this;
    }

    /**
     * 设置浏览器语言
     *
     * @param language 语言代码（如"zh-CN"、"en-US"）
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setLanguage(String language) {
        if (driver != null) {
            throw new BusinessException("Cannot set language after driver is initialized");
        }
        this.language = language;
        return this;
    }

    /**
     * 设置用户代理
     *
     * @param userAgent 用户代理字符串
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser setUserAgent(String userAgent) {
        if (driver != null) {
            throw new BusinessException("Cannot set userAgent after driver is initialized");
        }
        this.userAgent = ValueUtils.isBlank(userAgent) ? DEFAULT_USER_AGENT : userAgent;
        return this;
    }

    /**
     * 设置浏览器窗口尺寸
     * 可以在driver初始化前或后设置
     *
     * @param dimension 窗口尺寸
     * @return Browser实例
     */
    public Browser setDimension(Dimension dimension) {
        this.dimension = dimension;
        if (driver != null) {
            driver.manage().window().setSize(dimension);
        }
        return this;
    }

    /**
     * 添加自定义浏览器能力
     *
     * @param key 能力键
     * @param value 能力值
     * @return Browser实例
     * @throws BusinessException 如果driver已初始化
     */
    public Browser addCapability(String key, String value) {
        if (driver != null) {
            throw new BusinessException("Cannot add capability after driver is initialized");
        }
        this.capabilities.put(key, value);
        return this;
    }

    /**
     * 截图并保存到指定目录
     * @param fileDir
     * @param filename
     * @return
     */
    private boolean takeScreenshot(String fileDir, String filename) {
        try {
            byte[] screenshot = this.takeScreenshot();
            Path screenshotPath = Paths.get(fileDir, filename);
            Files.createDirectories(screenshotPath.getParent());
            Files.write(screenshotPath, screenshot);
            return true;
        }catch (IOException e) {
            log.error("保存截图失败: {}", e.getMessage());
            return false;
        }
    }

    // ============ 静态工厂方法 ============

    /**
     * 创建默认配置的Browser实例
     *
     * @return 默认配置的Browser实例
     */
    public static Browser createDefault() {
        return new Browser()
                .setHeadless(false)
                .setLoadImages(true)
                .setStealthMode(true)
                .setTimeoutMs(60000);
    }

    /**
     * 创建无头模式的Browser实例
     *
     * @return 配置为无头模式且不加载图片的Browser实例
     */
    public static Browser createHeadless() {
        return new Browser()
                .setHeadless(true)
                .setLoadImages(true)
                .setStealthMode(true)
                .setTimeoutMs(60000);
    }

    /**
     * 创建带代理的Browser实例
     *
     * @param proxyServer 代理服务器地址
     * @return 配置了代理和反检测模式的Browser实例
     */
    public static Browser createWithProxy(String proxyServer) {
        return new Browser()
                .setProxyServer(proxyServer)
                .setHeadless(false)
                .setLoadImages(true)
                .setStealthMode(true)
                .setTimeoutMs(60000);
    }
}