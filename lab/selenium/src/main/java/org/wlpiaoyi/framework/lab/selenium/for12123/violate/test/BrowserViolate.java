package org.wlpiaoyi.framework.lab.selenium.for12123.violate.test;

import com.google.gson.Gson;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.openqa.selenium.By;
import org.openqa.selenium.WebElement;
import org.wlpiaoyi.framework.lab.selenium.Browser;
import org.wlpiaoyi.framework.lab.selenium.for12123.BrowserBase;
import org.wlpiaoyi.framework.lab.selenium.for12123.DateRangPickerSelector;
import org.wlpiaoyi.framework.lab.selenium.for12123.violate.excel.ExcelWriter;
import org.wlpiaoyi.framework.lab.selenium.utils.WebElementUtils;
import org.wlpiaoyi.framework.utils.DateUtils;
import org.wlpiaoyi.framework.utils.ValueUtils;
import org.wlpiaoyi.framework.utils.data.ReaderUtils;
import org.wlpiaoyi.framework.utils.data.WriterUtils;
import org.wlpiaoyi.framework.utils.exception.BusinessException;
import org.wlpiaoyi.framework.utils.gson.GsonBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
public class BrowserViolate extends BrowserBase {

    public static final List<String> itemTypes = new ArrayList(){{
        add("未处理");
        add("未交款");
    }};

    private static final String WEB_API = "https://sc.122.gov.cn/web/api";

    public BrowserViolate(int type){
        super(type);
    }


    public void runBiz(String[] args, List<Map<String, String>> itemsList, List<String> errorCarNos, List<String> noItemCarNos, List<String> unRunCarNos){
        unRunCarNos.clear();
        unRunCarNos.addAll(Arrays.asList(args));
        int randomBaseTimer = org.wlpiaoyi.framework.lab.selenium.Browser.getAppConfigInt("randomBaseTimer", 5000);
        int refreshEvery = org.wlpiaoyi.framework.lab.selenium.Browser.getAppConfigInt("refreshEvery", 1);
        int total = args.length;
        log.info("BrowserViolate.runBiz 开始 | 车牌 {} 个 | randomBaseTimer {}ms | refreshEvery {}",
                total, randomBaseTimer, refreshEvery);
        int itCount = 0;
        int successNum = 0;
        int emptyNum = 0;
        int failNum = 0;
        long beginTime = System.currentTimeMillis();
        for(String arg : args){
            itCount++;
            unRunCarNos.remove(arg);
            arg = arg.trim();
            String tag = "[" + itCount + "/" + total + "]";
            log.info("BrowserViolate.runBiz {} {} 查询中...", tag, arg);
            String result;
            try{
                if(this.getBrowser().isClosed()){
                    log.warn("BrowserViolate.runBiz {} {} 浏览器已关闭，中止本轮", tag, arg);
                    break;
                }
                if (itCount % refreshEvery == 0) this.browser.refresh();
                String finalArg = arg;
                List<Map<String, String>> items = new ArrayList<>();
                boolean searchRes = WebElementUtils.whileDo(times -> {
                    WebElementUtils.pauseRandom(randomBaseTimer, Math.max(2000, randomBaseTimer/5));
                    items.clear();
                    try{
                        items.addAll(search(finalArg));
                        return true;
                    }catch (BusinessException e){
                        if (e.getCode() == 404){
                            browser.refresh();
                            return false;
                        }else{
                            throw e;
                        }
                    }
                }, 5);
                if (!searchRes){
                    throw new BusinessException("BrowserViolate.runBiz.search 重试超时");
                }
                if(ValueUtils.isBlank(items)){
                    errorCarNos.add(arg);
                    emptyNum++;
                    result = "无数据";
                }else{
                    itemsList.addAll(items);
                    successNum++;
                    result = "有数据 " + items.size() + " 条";
                }
            }catch (NullPointerException npe){
                log.error("BrowserViolate.runBiz {} {} 浏览器已关闭，中止本轮", tag, arg, npe);
                break;
            }catch (Exception e){
                log.error("BrowserViolate.runBiz {} {} 查询失败: {}", tag, arg, e.getMessage(), e);
                noItemCarNos.add(arg);
                failNum++;
                result = "失败";
            }
            writeExcel(itemsList, errorCarNos, noItemCarNos);
            long usedMs = System.currentTimeMillis() - beginTime;
            long remainMs = usedMs / itCount * (total - itCount);
            log.info("BrowserViolate.runBiz {} {} {} | 进度 {}% | 有数据 {} · 无数据 {} · 失败 {} | 已用 {} · 剩余约 {}",
                    tag, arg, result, itCount * 100 / Math.max(total, 1),
                    successNum, emptyNum, failNum, formatDuration(usedMs), formatDuration(remainMs));
        }
        int doneNum = successNum + emptyNum + failNum;
        log.info("BrowserViolate.runBiz 结束 | 完成 {}/{} | 有数据 {} · 无数据 {} · 失败 {} | 总用时 {}",
                doneNum, total, successNum, emptyNum, failNum, formatDuration(System.currentTimeMillis() - beginTime));
    }

    /** 毫秒转成 1h02m03s / 2m05s / 35s */
    private static String formatDuration(long ms) {
        long seconds = Math.max(ms, 0) / 1000;
        long h = seconds / 3600;
        long m = seconds % 3600 / 60;
        long s = seconds % 60;
        if (h > 0) {
            return String.format("%dh%02dm%02ds", h, m, s);
        }
        if (m > 0) {
            return String.format("%dm%02ds", m, s);
        }
        return s + "s";
    }

    @SneakyThrows
    public boolean start(){
        log.info("BrowserViolate.start in. 启动浏览器");
        if(!super.start()) return false;
        this.browser.listenBrowser(WEB_API);
        WebElementUtils.pauseRandom(5000, 1000);
        if (Browser.getAppConfigBoolean("downloadVehicleExcel", true)) {
            File file = new File(CONFIG_PATH + "/机动车信息查询.xls");
            if (isCreatedToday(file)) {
                log.info("BrowserViolate.start. 机动车信息查询文件今天已更新，跳过下载:{}", file.getAbsolutePath());
            } else {
                this.enterVehMicroAppAndDownload();
            }
        } else {
            log.info("BrowserViolate.start. 配置 downloadVehicleExcel=false，跳过下载机动车信息查询文件");
        }
        this.openAndLogin();
        WebElementUtils.pauseRandom();
        String[] allCarNos = ReaderUtils.loadString(CONFIG_PATH + "/12123违章车牌号.txt", null).split("\n");
        log.info("BrowserViolate.start prepare. allCarNos:{}", allCarNos);
        String[][] allArraies = filterCarNosByVehicleExcel(allCarNos);
        String[] carNos = allArraies[0];
        {
            String[] unCarNos = allArraies.length > 1 ? allArraies[1] : new String[0];
            String pathDateName = DateUtils.formatDate(new Date(), "YY年MM月dd日");
            String fileTimeName = DateUtils.formatDate(new Date(), "HHmmss");
            File dataPath = new File(DATA_PATH + "/" + pathDateName);
            if(!dataPath.exists())
                dataPath.mkdirs();
            List<String> unCarNoList = Arrays.stream(unCarNos)
                    .filter(ValueUtils::isNotBlank)
                    .map(String::trim)
                    .collect(Collectors.toList());
            if (ValueUtils.isNotBlank(unCarNoList)) {
                File outFile = new File(dataPath.getPath() + "/排除-确认无违章的机动车-" + fileTimeName + ".txt");
                WriterUtils.overwrite(outFile, String.join("\n", unCarNoList).getBytes());
                log.info("BrowserViolate.start. 排除车牌 {} 个，已写入:{}", unCarNoList.size(), outFile.getAbsolutePath());
            } else {
                log.info("BrowserViolate.start. 没有需要排除的车牌");
            }
        }
        List<Map<String, String>> itemsList = new ArrayList<>();
        List<String> errorCarNos = new ArrayList<>();
        List<String> noItemCarNos = new ArrayList<>();
        List<String> unRunCarNos = new ArrayList<>();
        try{
            runBiz(carNos, itemsList, errorCarNos, noItemCarNos, unRunCarNos);
            if(this.browser.isClosed()){
                throw new BusinessException("浏览器已关闭");
            }
            int unDoNum = noItemCarNos.size();
            log.info("BrowserViolate.doing check. {}/{}", unDoNum, carNos.length);
            if(Float.valueOf(unDoNum) / Float.valueOf(carNos.length) > 0.35){
                carNos = new String[unDoNum];
                for (int i = 0; i < noItemCarNos.size(); i++) {
                    carNos[i + errorCarNos.size()] = noItemCarNos.get(i);
                }
                noItemCarNos.clear();
                log.info("BrowserViolate.agin alert. begin:{}", carNos);
                runBiz(carNos, itemsList, errorCarNos, noItemCarNos, unRunCarNos);
                log.info("BrowserViolate.agin alert. end");
            }
            itemsList.clear();
        }finally {
            try{
                this.browser.quit();
            }catch (Exception e){};
            try{
                writeExcel(itemsList, errorCarNos, noItemCarNos);
            }catch (Exception e){}
            log.info("BrowserViolate.start out");
        }
        return true;
    }


    @SneakyThrows
    public void writeExcel(List<Map<String, String>> itemsList, List<String> errorCarNos, List<String> noItemCarNos){
        log.info("BrowserViolate.writeExcel in. 输出数据：itemsList.Size:{}", itemsList.size());
        String pathDateName = DateUtils.formatDate(new Date(), "YY年MM月dd日");
        String fileTimeName = DateUtils.formatDate(new Date(), "HHmmss");
        File dataPath = new File(DATA_PATH + "/" + pathDateName);
        if(!dataPath.exists())
            dataPath.mkdirs();
        if(!itemsList.isEmpty()){
            Gson gson = GsonBuilder.gsonDefault();
            WriterUtils.overwrite(new File(dataPath.getPath() + "/违法记录" + fileTimeName + ".txt"), gson.toJson(itemsList).getBytes());
            OutputStream os = new FileOutputStream(dataPath.getPath() + "/违法记录" + fileTimeName + ".xlsx");
            ExcelWriter.exportData(itemsList).write(os);
            os.flush();
            os.close();
        }
        if(ValueUtils.isNotBlank(errorCarNos)){
            log.info("BrowserViolate.writeExcel error. 输出数据：警告-无违法记录:{}", ValueUtils.toString(errorCarNos));
            WriterUtils.overwrite(new File(dataPath.getPath() + "/警告-无违法记录-" + fileTimeName  + ".txt"), ValueUtils.toString(errorCarNos).getBytes());
        }
        if((ValueUtils.isNotBlank(noItemCarNos))){
            log.info("BrowserViolate.writeExcel.noItem. 输出数据：异常-列表无数据:{}", ValueUtils.toString(noItemCarNos));
            WriterUtils.overwrite(new File(dataPath.getPath() + "/异常-列表无数据-" + fileTimeName  + ".txt"), ValueUtils.toString(noItemCarNos).toString().getBytes());
        }
        log.info("writeExcel.end. 输出数据：itemsList.Size:{}", itemsList.size());
    }

    boolean goingToXJWFXXCX(){
        var panelEle = browser.getDriver()
                .findElement(By.id("pane-ywgl"));
        var children = WebElementUtils.getChildrenByClass(panelEle, "unit-ywgl-container");
        if (ValueUtils.isBlank(children)){
            return false;
        }
        children = WebElementUtils.getChildrenByClass(children.getFirst(), "unit-ywgl-stat-info");
        if (ValueUtils.isBlank(children)){
            return false;
        }
        children = WebElementUtils.getChildrenByClass(children.getFirst(), "unit-card-menu-box");
        if (ValueUtils.isBlank(children)){
            return false;
        }
        children = WebElementUtils.getChildrenByTag(children.getFirst(), "div");
        if (ValueUtils.isBlank(children)){
            return false;
        }
        children = children.get(1).findElements(By.xpath("div/div/div"));
        if(ValueUtils.isBlank(children)){
            return false;
        }
        if(children.size() < 2){
            return false;
        }
        WebElementUtils.click(this.browser, WebElementUtils.getChildrenByClass(children.get(1),"menu-item").getFirst());
        return true;
    }

    /** 文件存在且最后写入日期（本地时区）为今天。覆盖写入会保留创建时间，所以不用 creationTime */
    private static boolean isCreatedToday(File file) {
        if (!file.exists()) {
            return false;
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(file.toPath(), BasicFileAttributes.class);
            LocalDate modifiedDate = attrs.lastModifiedTime().toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
            log.info("BrowserViolate.isCreatedToday. file:{}, modifiedDate:{}", file.getAbsolutePath(), modifiedDate);
            return LocalDate.now().equals(modifiedDate);
        } catch (Exception e) {
            log.warn("BrowserViolate.isCreatedToday. 读取文件修改时间失败:{}", file.getAbsolutePath(), e);
            return false;
        }
    }

    void openAndLogin(){
        log.info("BrowserViolate.openAndLogin in. 启动浏览器");
        this.browser.navigateTo(this.browserUlr);
        WebElementUtils.pauseRandom(5000, 1000);
        log.info("BrowserViolate.openAndLogin.menu. 开始进入下级违法信息查询菜单");
        WebElementUtils.whileDo((times) -> goingToXJWFXXCX(), 10);
        log.info("BrowserViolate.openAndLogin out. 启动浏览器");
    }

    /**
     * 点击业务卡片进入车辆微应用，选择号牌种类并触发下载。
     */
    private void enterVehMicroAppAndDownload() {
        // 进入违法车辆下载页面，成功标志：出现 qiankun 微应用容器
        log.info("BrowserViolate.openAndLogin.enter. 开始点击业务卡片进入微应用");
        if(!WebElementUtils.whileDo(times -> {
            try {
                log.info("BrowserViolate.openAndLogin.enter. 第{}次尝试定位 pane-ywgl", 3 - times);
                var panelEle = browser.getDriver()
                        .findElement(By.id("pane-ywgl"));
                log.info("BrowserViolate.openAndLogin.enter. 已找到 pane-ywgl, displayed:{}", panelEle.isDisplayed());
                var containerEl = panelEle.findElement(By.className("unit-ywgl-container"));
                var statInfoEl = containerEl.findElement(By.className("unit-ywgl-stat-info"));
                var cardEl = statInfoEl.findElement(By.className("unit-card-list"));
                var cardChildren = WebElementUtils.getDirectChildren(cardEl);
                log.info("BrowserViolate.openAndLogin.enter. unit-card-list 子卡片数:{}", cardChildren.size());
                WebElement headerEl = cardChildren.get(1).findElement(By.className("el-card__header"));
                log.info("BrowserViolate.openAndLogin.enter. 点击第2张卡片 header, text:{}", WebElementUtils.getValue(headerEl));
                WebElementUtils.click(browser, headerEl);
                Thread.sleep(200);
                log.info("BrowserViolate.openAndLogin.enter. 已点击卡片，等待微应用加载 3000ms");
                return true;
            } catch (Exception e) {
                log.warn("BrowserViolate.openAndLogin.enter. 进入微应用失败, remain:{}, err:{}", times, e.getMessage(), e);
                return false;
            }
        }, 3)){
            log.error("BrowserViolate.openAndLogin.enter. 3次尝试后仍未出现 qiankun wrapper");
            throw new BusinessException("进入违法车辆下载页面失败");
        }
        log.info("BrowserViolate.openAndLogin.enter. 微应用容器已就绪");
        WebElementUtils.pauseRandom();
        log.info("BrowserViolate.openAndLogin.form. 开始定位微应用表单");
        var bodyEl = browser.getDriver()
                .findElement(By.id("__qiankun_microapp_wrapper_for_tmri_unit_veh__"));
        var appEL = bodyEl.findElement(By.id("app"));
        var elCardBodyEl = appEL.findElement(By.className("el-card__body"));
        var formEl = elCardBodyEl.findElement(By.tagName("form"));
        var elRowEls = WebElementUtils.getChildrenByClass(formEl, "el-row");
        log.info("BrowserViolate.openAndLogin.form. form el-row 数量:{}", elRowEls.size());
        // 下拉选择 小型新能源汽车
        var elColELs = WebElementUtils.getChildrenByClass(elRowEls.get(1), "el-col");
        log.info("BrowserViolate.openAndLogin.form. 第2行 el-col 数量:{}", elColELs.size());
        var elSelectEl = elColELs.getFirst().findElement(By.className("el-select"));
        log.info("BrowserViolate.openAndLogin.form. 点击号牌种类下拉");
        WebElementUtils.click(browser, elSelectEl);
        WebElementUtils.pauseRandom();
        var body = this.browser.getDriver().findElement(By.xpath("//body"));
        var poperEles = WebElementUtils.getAllChildrenByClass(body, "el-select__popper");
        List<WebElement> displayNotNone = poperEles.stream()
                .filter(e -> {
                    String display = e.getCssValue("display");
                    return display != null && !"none".equalsIgnoreCase(display);
                })
                .collect(Collectors.toList());
        log.info("BrowserViolate.openAndLogin.form. 下拉弹层总数:{}, 可见:{}", poperEles.size(), displayNotNone.size());
        var dropdownEles = WebElementUtils.getAllChildrenByClass(displayNotNone.getFirst(), "el-select-dropdown__list");
        var liEles = WebElementUtils.getChildrenByTag(dropdownEles.getFirst(), "li");
        log.info("BrowserViolate.openAndLogin.form. 下拉选项数:{}, 将点击第5项(index=4), text:{}",
                liEles.size(), WebElementUtils.getValue(liEles.get(4)));
        WebElementUtils.click(this.getBrowser(), liEles.get(4));
        log.info("BrowserViolate.openAndLogin.form. 已选择号牌种类");

        WebElementUtils.pauseRandom();
        var buttonELs = elRowEls.getLast().findElements(By.tagName("button"));
        log.info("BrowserViolate.openAndLogin.form. 末行按钮数:{}, 将点击最后一个, text:{}",
                buttonELs.size(), WebElementUtils.getValue(buttonELs.getLast()));
        this.browser.clearDownloadedFilePaths();
        WebElementUtils.click(browser, buttonELs.getLast());
        log.info("BrowserViolate.openAndLogin.form. 已点击下载按钮，等待下载完成");
        String downloadedPath = this.browser.waitDownloadedFilePath();
        Path source = Paths.get(downloadedPath);
        Path target = Paths.get(CONFIG_PATH, "机动车信息查询.xls");
        try {
            Files.createDirectories(target.getParent());
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new BusinessException("移动机动车信息查询文件失败: " + source + " -> " + target, e);
        }
        log.info("BrowserViolate.openAndLogin.form. 机动车信息查询文件已保存:{}", target.toAbsolutePath());
    }

    List<Map<String, String>> search(String text){
        this.checkValid();
        log.info("BrowserViolate.search in. 搜索：{}", text);
        List<WebElement>  labelEles;
        WebElement cardBodyEl;
        try{

            {
                WebElementUtils.pauseRandom();
                var rootAppEle = this.browser.getDriver().findElement(By.id("app"));
                var qiankunChildEle = rootAppEle.findElement(By.id("qiankunChild"));
                var appEle = qiankunChildEle.findElement(By.id("app"));
                var children = WebElementUtils.getChildrenByTag(appEle, "div");
                children = WebElementUtils.getChildrenByClass(children.getFirst(), "el-card");
                cardBodyEl = WebElementUtils.getChildrenByClass(children.getFirst(), "el-card__body").getFirst();
                labelEles = WebElementUtils.getAllChildrenByClass(cardBodyEl, "el-form-item__label");
                log.info("BrowserViolate.search.form. 已定位查询表单, 表单项数量:{}", labelEles.size());
            }
//        {
//            WebElementUtils.pauseRandom();
//            var childDivEl = WebElementUtils.getDirectChildren(cardBodyEl).getFirst();
//            var elRowEl = WebElementUtils.getDirectChildren(childDivEl).getLast();
//            var elColEl = WebElementUtils.getDirectChildren(elRowEl).getLast();
//            var itemEl = WebElementUtils.getDirectChildren(elColEl).getFirst();
//            var contentEle = WebElementUtils.getChildrenByClass(itemEl, "el-form-item__content").getLast();
//            // 点击重置按钮，清除输入内容
//            log.info("BrowserViolate.search.reset. 点击重置按钮，清除输入内容");
//            WebElementUtils.click(this.browser, WebElementUtils.getChildrenByTag(contentEle, "button").getLast());
//        }
            for (var labelEle : labelEles){
                WebElementUtils.pauseRandom();
                String label = WebElementUtils.getValue(labelEle);
                log.info("BrowserViolate.search.label. 处理表单项:{}", label);
                var parentEle = WebElementUtils.getParentSafely(labelEle);
                var contentEles = WebElementUtils.getChildrenByClass(parentEle, "el-form-item__content");
                if ("号牌种类".equals(label)){
                    //选择小型新能源汽车
                    log.info("BrowserViolate.search.plateType. 选择小型新能源汽车");
                    var selectEle = WebElementUtils.getChildrenByClass(contentEles.getFirst(),"el-select");
                    WebElementUtils.click(this.browser, selectEle.getFirst());
                    var body = this.browser.getDriver().findElement(By.xpath("//body"));
                    var poperEles = WebElementUtils.getAllChildrenByClass(body, "el-select__popper");
                    List<WebElement> displayNotNone = poperEles.stream()
                            .filter(e -> {
                                String display = e.getCssValue("display");
                                return display != null && !"none".equalsIgnoreCase(display);
                            })
                            .collect(Collectors.toList());
                    log.info("BrowserViolate.search.plateType. 可见下拉数量:{}/{}", displayNotNone.size(), poperEles.size());
                    var dropdownEles = WebElementUtils.getAllChildrenByClass(displayNotNone.getFirst(), "el-select-dropdown__list");
                    var liEles = WebElementUtils.getChildrenByTag(dropdownEles.getFirst(), "li");
                    log.info("BrowserViolate.search.plateType. 点击第4项, 选项数量:{}, 文本:{}", liEles.size(), WebElementUtils.getValue(liEles.get(3)));
                    WebElementUtils.click(this.getBrowser(), liEles.get(3));
                }else if ("号牌号码".equals(label)){
                    //输入车牌号
                    log.info("BrowserViolate.search.plateNo. 输入车牌号:{}", text);
                    var elInputEl = WebElementUtils.getDirectChildren(contentEles.getFirst()).getLast();
                    var inputEle = elInputEl.findElement(By.xpath("div/input"));
                    WebElementUtils.setValue(inputEle, text);
                    log.info("BrowserViolate.search.plateNo. 车牌号已填入, 当前值:{}", WebElementUtils.getValue(inputEle));
                }else if ("违法时间".equals(label)){
                    //选择时间：先点开输入框，再等弹出的日期范围面板出现
                    log.info("BrowserViolate.search.date. 选择时间：点开日期输入框");
                    var dateContextEl = WebElementUtils.getDirectChildren(contentEles.getFirst()).getLast();
                    WebElementUtils.click(this.browser, dateContextEl);
                    WebElement dateRangeEl = null;
                    // 页面上可能残留隐藏的 el-date-range-picker，只取当前可见的那个
                    for (int n = 0; n < 3 && dateRangeEl == null; n++) {
                        try {
                            Thread.sleep(200);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new BusinessException("日期面板等待被中断");
                        }
                        var pickerEles = this.browser.getDriver().findElements(By.className("el-date-range-picker"));
                        int visibleCount = 0;
                        for (WebElement el : pickerEles) {
                            try {
                                if (el.isDisplayed()) {
                                    visibleCount++;
                                    if (dateRangeEl == null) {
                                        dateRangeEl = el;
                                    }
                                }
                            } catch (Exception ignored) {
                            }
                        }
                        if (dateRangeEl == null){
                            WebElementUtils.pauseRandom();
                        }
                        log.info("BrowserViolate.search.date. 查找可见日期面板, 第{}次, 面板总数:{}, 可见数:{}", n + 1, pickerEles.size(), visibleCount);
                    }
                    if (dateRangeEl == null) {
                        log.warn("BrowserViolate.search.date. 未找到日期范围选择器");
                        throw new BusinessException(404, "未找到日期范围选择器");
                    }
                    int searchMonthsBack = org.wlpiaoyi.framework.lab.selenium.Browser.getAppConfigInt("searchMonthsBack", 6);
                    LocalDate dateFrom = LocalDate.now().minusMonths(searchMonthsBack);
                    LocalDate dateTo = LocalDate.now();
                    log.info("BrowserViolate.search.date. 查询区间：{} 至 {} (往前{}个月)", dateFrom, dateTo, searchMonthsBack);
                    DateRangPickerSelector.selectDateRange(dateRangeEl, dateFrom, dateTo);
                    log.info("BrowserViolate.search.date. 日期区间已选择");
                }else if ("缴费状态".equals(label)){
                    //选择缴费状态
                    log.info("BrowserViolate.search.payStatus. 选择缴费状态");
                    var selectEle = WebElementUtils.getChildrenByClass(contentEles.getFirst(),"el-select");
                    WebElementUtils.click(this.browser, selectEle.getFirst());
                    var body = this.browser.getDriver().findElement(By.xpath("//body"));
                    var poperEles = WebElementUtils.getAllChildrenByClass(body, "el-select__popper");
                    List<WebElement> displayNotNone = poperEles.stream()
                            .filter(e -> {
                                String display = e.getCssValue("display");
                                return display != null && !"none".equalsIgnoreCase(display);
                            })
                            .collect(Collectors.toList());
                    log.info("BrowserViolate.search.payStatus. 可见下拉数量:{}/{}", displayNotNone.size(), poperEles.size());
                    var dropdownEles = WebElementUtils.getAllChildrenByClass(displayNotNone.getFirst(), "el-select-dropdown__list");
                    var liEles = WebElementUtils.getChildrenByTag(dropdownEles.getFirst(), "li");
                    log.info("BrowserViolate.search.payStatus. 点击第2项, 选项数量:{}, 文本:{}", liEles.size(), WebElementUtils.getValue(liEles.get(1)));
                    WebElementUtils.click(this.getBrowser(), liEles.get(1));
                }else{
                    log.info("BrowserViolate.search.label. 跳过表单项:{}", label);
                }
            }
        }catch (Exception e){
            if (e instanceof BusinessException) throw e;
            else throw new BusinessException(1000, "表单操作异常", e);
        }

        {
            boolean exportEnabled;
            try{
                var children = WebElementUtils.getDirectChildren(cardBodyEl);
                var itemEls = WebElementUtils.getDirectChildren(children.get(1));
                var divEls = WebElementUtils.getDirectChildren(itemEls.get(2));
                var exportBtn = WebElementUtils.getDirectChildren(divEls.getLast()).getFirst();
                // disabled / aria-disabled="true" / is-disabled 表示没有数据
                String exportCls = exportBtn.getAttribute("class");
                String ariaDisabled = exportBtn.getAttribute("aria-disabled");
                boolean exportDisabled = !exportBtn.isEnabled()
                        || "true".equalsIgnoreCase(ariaDisabled)
                        || (exportCls != null && exportCls.contains("is-disabled"));
                exportEnabled = !exportDisabled;
            }catch (Exception ex){
                exportEnabled = false;
            }
            if (!exportEnabled){
                var res = this.submitSearchAndReadTable(cardBodyEl, text);
                if (res != null) {
                    return res;
                }
            }
        }
        WebElementUtils.pauseRandom();
        var children = WebElementUtils.getDirectChildren(cardBodyEl);
        var itemEls = WebElementUtils.getDirectChildren(children.get(1));
        var divEls = WebElementUtils.getDirectChildren(itemEls.get(2));
        var exportBtn = WebElementUtils.getDirectChildren(divEls.getLast()).getFirst();
        // disabled / aria-disabled="true" / is-disabled 表示没有数据
        String exportCls = exportBtn.getAttribute("class");
        String ariaDisabled = exportBtn.getAttribute("aria-disabled");
        boolean exportDisabled = !exportBtn.isEnabled()
                || "true".equalsIgnoreCase(ariaDisabled)
                || (exportCls != null && exportCls.contains("is-disabled"));
        if (exportDisabled) {
            log.info("BrowserViolate.search.export. 导出按钮已禁用, 没有数据, 车牌号:{}", text);
            return new ArrayList<>();
        }
        // 点击导出按钮。下载完成事件已在 listenBrowser 里挂好，这里只取这一次的文件路径
        log.info("BrowserViolate.search.export. 点击导出按钮, 按钮文本:{}", WebElementUtils.getValue(exportBtn));
        String excelPath;
        try {
            this.browser.clearDownloadedFilePaths();
            WebElementUtils.click(this.browser, exportBtn);
            excelPath = this.browser.waitDownloadedFilePath();
        } catch (Exception e) {
            if (Thread.currentThread().isInterrupted()) {
                throw e;
            }
            log.warn("BrowserViolate.search.export. 导出下载失败，改为直接读取列表, 车牌号:{}, err:{}", text, e.getMessage());
            var res = this.submitSearchAndReadTable(cardBodyEl, text);
            if (res == null) {
                log.warn("BrowserViolate.search.export. 列表有多页或加载超时，无法直接读取, 车牌号:{}", text);
                throw e;
            }
            log.info("BrowserViolate.search out. 搜索：{}, 列表读取行数:{}", text, res.size());
            return res;
        }
        log.info("BrowserViolate.search out. 搜索：{}", text);
        File file = new File(excelPath);
        var res = readExportedExcel(file);
        file.delete();
        return res;
    }

    /**
     * 点击搜索并等待列表加载。分页总数为 1 时直接读表格行返回；
     * 加载超时或有多页时返回 null，表示无法直接从列表读取。
     */
    private List<Map<String, String>> submitSearchAndReadTable(WebElement cardBodyEl, String text) {
        var childDivEl = WebElementUtils.getDirectChildren(cardBodyEl).getFirst();
        var elRowEl = WebElementUtils.getDirectChildren(childDivEl).getLast();
        var elColEl = WebElementUtils.getDirectChildren(elRowEl).getLast();
        var itemEl = WebElementUtils.getDirectChildren(elColEl).getFirst();
        var contentEle = WebElementUtils.getChildrenByClass(itemEl, "el-form-item__content").getLast();
        // 点击搜索按钮。监听已在 listenBrowser 里挂好，这里只接收这一次查询的返回
        log.info("BrowserViolate.search.submit. 点击搜索按钮，搜索输入内容");
        this.browser.beginCaptureWebApi();
        WebElementUtils.click(this.browser, WebElementUtils.getChildrenByTag(contentEle, "button").getFirst());
        String apiBody = this.browser.waitWebApiBody();
        this.browser.endCaptureWebApi();
        log.info("BrowserViolate.search.api. {} 返回:{}", WEB_API, apiBody);
        List<WebElement> children = null;
        int i = 10;
        boolean loaded = false;
        while (i-- > 0){
            WebElementUtils.pauseRandom();
            children = WebElementUtils.getDirectChildren(cardBodyEl);
            log.info("BrowserViolate.search.waitData. 等待数据加载完成, 剩余次数:{}, 子节点数:{}", i, children.size());
            if (children.size() >= 3){
                // 数据加载已经完成
                log.info("BrowserViolate.search.waitData. 数据加载已经完成, 子节点数:{}", children.size());
                loaded = true;
                break;
            }
        }
        if (!loaded) {
            log.warn("BrowserViolate.search.waitData. 等待数据加载超时");
            return null;
        }
        var itemEls = WebElementUtils.getDirectChildren(children.get(1));
        var paginationEl = itemEls.getLast().findElement(By.className("pagination"));
        var pageJumpEl = paginationEl.findElement(By.className("page-jump"));
        var totalEl = pageJumpEl.findElement(By.className("total"));
        int total = Integer.parseInt(WebElementUtils.getValue(totalEl));
        if (total != 1) {
            return null;
        }
        var res = new ArrayList<Map<String, String>>();
        var dataEl = itemEls.get(itemEls.size() - 2);
        var tableEl = dataEl.findElement(By.className("el-table__body"));
        var tbodyEl = tableEl.findElement(By.tagName("tbody"));
        var trEls = WebElementUtils.getDirectChildren(tbodyEl);
        for (var trEl : trEls){
            var tdEls = WebElementUtils.getDirectChildren(trEl);
            int tdI = 0;
            int tdf = 1;
            Map<String, String> re = HashMap.newHashMap(7);
            re.put(ExcelWriter.getCELL_HEADS().get(0), "小型新能源汽车");
            re.put(ExcelWriter.getCELL_HEADS().get(1), "川" + text);
            for (var tdEl : tdEls){
                tdI ++;
                if (tdI == 5){
                    tdf --;
                    continue;
                }
                var divEl = tdEl.findElement(By.xpath("div"));
                var value = WebElementUtils.getValue(divEl);
                re.put(ExcelWriter.getCELL_HEADS().get(tdI + tdf), value);
            }
            res.add(re);
        }
        return res;
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 按表头读取导出的 Excel。优先用「违法时间」所在行作为表头，每行一个 Map
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>file</b>
     * {@link File}
     * 本次下载完成的 Excel
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/9 17:59</p>
     * <p><b>{@code @return:}</b>{@link List}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private List<Map<String, String>> readExportedExcel(File file) {
        log.info("BrowserViolate.search.export. 读取Excel:{}", file.getAbsolutePath());
        DataFormatter formatter = new DataFormatter();
        List<Map<String, String>> rows = new ArrayList<>();
        try (InputStream in = new FileInputStream(file);
             Workbook workbook = WorkbookFactory.create(in)) {
            if (workbook.getNumberOfSheets() == 0) {
                log.warn("BrowserViolate.search.export. Excel没有工作表");
                return rows;
            }
            Sheet sheet = workbook.getSheetAt(0);
            int headerIndex = findHeaderRow(sheet, formatter);
            Row header = sheet.getRow(headerIndex);
            if (header == null) {
                log.warn("BrowserViolate.search.export. Excel没有表头");
                return rows;
            }
            List<String> heads = new ArrayList<>();
            for (int c = 0; c < header.getLastCellNum(); c++) {
                heads.add(formatter.formatCellValue(header.getCell(c)).trim());
            }
            log.info("BrowserViolate.search.export. 表头行:{}, 表头:{}", headerIndex + 1, heads);
            for (int r = headerIndex + 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                Map<String, String> item = new LinkedHashMap<>();
                boolean blank = true;
                for (int c = 0; c < heads.size(); c++) {
                    String key = heads.get(c);
                    if (key.isEmpty()) {
                        continue;
                    }
                    String value = formatter.formatCellValue(row.getCell(c)).trim();
                    if (!value.isEmpty()) {
                        blank = false;
                    }
                    item.put(key, value);
                }
                if (blank) {
                    continue;
                }
                rows.add(item);
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("读取导出Excel失败: " + file.getAbsolutePath(), e);
        }
        log.info("BrowserViolate.search.export. Excel读取完成, 行数:{}", rows.size());
        return rows;
    }

    /**
     * 读取 机动车信息查询.xls 的「号牌号码」列，只保留同时出现在 allCarNos 里的车牌，保持 txt 中的顺序。
     * Excel 车牌带省份前缀（如 川ADW1986），txt 不带（如 ADW1986），比对时去掉前缀。
     */
    private String[][] filterCarNosByVehicleExcel(String[] allCarNos) {
        File file = new File(CONFIG_PATH + "/机动车信息查询.xls");
        if (!isCreatedToday(file)) {
            log.info("BrowserViolate.filterCarNos. 机动车信息查询文件不存在或不是今天的，不做筛选，使用全部车牌:{}", allCarNos.length);
            return new String[][]{allCarNos};
        }
        log.info("BrowserViolate.filterCarNos in. 读取机动车信息:{}", file.getAbsolutePath());
        Set<String> excelCarNos = new HashSet<>();
        DataFormatter formatter = new DataFormatter();
        try (InputStream in = new FileInputStream(file);
             Workbook workbook = WorkbookFactory.create(in)) {
            Sheet sheet = workbook.getSheetAt(0);
            int headerIndex = -1;
            int carNoCol = -1;
            int scanEnd = Math.min(sheet.getLastRowNum(), 7);
            for (int r = 0; r <= scanEnd && carNoCol < 0; r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                for (int c = 0; c < row.getLastCellNum(); c++) {
                    if ("号牌号码".equals(formatter.formatCellValue(row.getCell(c)).trim())) {
                        headerIndex = r;
                        carNoCol = c;
                        break;
                    }
                }
            }
            if (carNoCol < 0) {
                throw new BusinessException("机动车信息查询文件中没有「号牌号码」列");
            }
            for (int r = headerIndex + 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                String carNo = normalizeCarNo(formatter.formatCellValue(row.getCell(carNoCol)));
                if (!carNo.isEmpty()) {
                    excelCarNos.add(carNo);
                }
            }
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException("读取机动车信息查询文件失败: " + file.getAbsolutePath(), e);
        }

        Set<String> matched = new LinkedHashSet<>();
        Set<String> unMatched = new LinkedHashSet<>();
        for (String raw : allCarNos) {
            String carNo = normalizeCarNo(raw);
            if (!carNo.isEmpty() && excelCarNos.contains(carNo)) {
                matched.add(carNo);
            }else{
                unMatched.add(carNo);
            }
        }
        log.info("BrowserViolate.filterCarNos out. txt:{}, excel:{}, 交集:{}",
                allCarNos.length, excelCarNos.size(), matched.size());
        return new String[][]{matched.toArray(new String[0]), unMatched.toArray(new String[0])};
    }

    /** 去掉空白和开头的省份汉字，统一大写 */
    private static String normalizeCarNo(String carNo) {
        if (carNo == null) {
            return "";
        }
        return carNo.trim().replaceFirst("^[\\u4e00-\\u9fa5]+", "").toUpperCase();
    }

    /**
     * 前几行里找含「违法时间」的表头。找不到就用第一行。
     */
    private int findHeaderRow(Sheet sheet, DataFormatter formatter) {
        int scanEnd = Math.min(sheet.getLastRowNum(), 7);
        for (int r = 0; r <= scanEnd; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                continue;
            }
            for (int c = 0; c < row.getLastCellNum(); c++) {
                Cell cell = row.getCell(c);
                if ("违法时间".equals(formatter.formatCellValue(cell).trim())) {
                    return r;
                }
            }
        }
        return 0;
    }

    private void checkValid(){
        try{
            this.checkValid(() -> new Date().getTime());
        } catch (Exception e) {
            log.error("BrowserViolate.checkValid 获取时间选择器异常", e);
            System.exit(0);
        }
    }

    @SneakyThrows
    Map<String, String> getDetailInfo() {
        log.info("BrowserViolate.getDetailInfo in.");
        try {
            Map<String, String> itemMap = new HashMap<>();
            String errorMsg = null;
            int i = 30;
            while (i -- > 0){
                try {
                    Thread.sleep(1000);
                    List<WebElement> webElements = null;
                    WebElement webElement = null;
                    try{
                        webElement = browser.getDriver().findElement(By.id("view"));
                    }catch (Exception e){}
                    if(webElement == null){
                        continue;
                    }

                    try{
                        webElement = webElement.findElement(By.className("modal-body"));
                    }catch (Exception e){}
                    if(webElement == null){
                        log.warn("BrowserViolate.getDetailInfo while. not fund 查看详情 ele:modal-body");
                        continue;
                    }

                    try{
                        webElement = webElement.findElement(By.className("xqInfo"));
                    }catch (Exception e){}
                    if(webElement == null){
                        log.warn("BrowserViolate.getDetailInfo while. not fund 查看详情 ele:xqInfo");
                        continue;
                    }
                    try{
                        webElements = webElement.findElements(By.xpath("form/div"));
                    }catch (Exception e){}
                    if(ValueUtils.isBlank(webElements) || webElements.size() < 1){
                        log.warn("BrowserViolate.getDetailInfo while. not fund 查看详情 ele:form/div");
                        continue;
                    }
                    Thread.sleep(1000);
                    while (true){
                        Map<String, String> data = new HashMap<>();
                        boolean isGoon = false;
                        for (WebElement ele : webElements){
                            if(ele.findElements(By.xpath("span")).size() < 2){
                                continue;
                            }
                            List<WebElement> spans = ele.findElements(By.xpath("span"));
                            String name = spans.get(0).getText();
                            String value = spans.get(1).getText();
                            if(ValueUtils.isBlank(name) || ValueUtils.isBlank(value)){
                                log.info("BrowserViolate.getDetailInfo while. charles data field null, waiting ==================");
                                isGoon = true;
                                break;
                            }
                            data.put(name, value);
                        }
                        if(isGoon){
                            Thread.sleep(1000);
                            continue;
                        }
                        log.info("BrowserViolate.getDetailInfo while. charles data success:{}", GsonBuilder.gsonDefault().toJson(data));
                        itemMap.putAll(data);
                        break;
                    }
                    errorMsg = null;
                    break;
                } catch (InterruptedException e) {
                    log.warn("BrowserViolate.getDetailInfo while error. i:{}", i);
                    throw new RuntimeException(e);
                }
            }
            log.info("BrowserViolate.getDetailInfo out. {}", itemMap);
            if(i <= 0){
                throw new BusinessException("没有找到事故处理业务右上Tab");
            }
            if(ValueUtils.isNotBlank(errorMsg)){
                throw new BusinessException(errorMsg);
            }
            return itemMap;
        }finally {
            log.info("BrowserViolate.getDetailInfo click.start 查看详情: close");
            WebElement webElement = browser.getDriver().findElement(By.id("view"));
            WebElementUtils.click(browser, webElement.findElement(By.id("bind_close")));
            log.info("BrowserViolate.getDetailInfo click.end 查看详情: close");
            Thread.sleep(1000);
        }
    }

//    public Map<String, String> querySurvielDetail(String hphm, String xh, String cjjg, String cookies) throws IOException, InterruptedException {
//        Thread.sleep(5000);
//        String url = "https://sc.122.gov.cn/user/m/tsc/vio/querySurvielDetail";
//        Response<Map> response = HttpClient.instance(
//                        Request.initJson(url)
//                                .setHeader("Host","sc.122.gov.cn")
//                                .setHeader("Origin","https://sc.122.gov.cn")
//                                .setHeader("Referer","https://sc.122.gov.cn/views/memfyy/violation.html")
//                                .setHeader("Sec-Ch-Ua","\"Not/A)Brand\";v=\"8\", \"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\"")
//                                .setHeader("Sec-Ch-Ua-Mobile","?0")
//                                .setHeader("Sec-Ch-Ua-Platform:","\"Windows\"")
//                                .setHeader("Sec-Fetch-Dest","empty")
//                                .setHeader("Sec-Fetch-Mode","cors")
//                                .setHeader("Sec-Fetch-Site","same-origin")
//                                .setHeader("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36")
//                                .setHeader("X-Requested-With", "XMLHttpRequest")
//                                .setHeader("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
//                                .setHeader("Cookie", cookies)
//                                .setMethod(Request.Method.Post)
//                                .setParam("hpzl","52")
//                                .setParam("hphm","川" + hphm)
//                                .setParam("xh", xh)
//                                .setParam("cjjg",cjjg)
//                )
//                .setRpClazz(Map.class)
//                .response();
//        System.out.println(url + "?" + hphm + "," + xh);
//        Gson gson = GsonBuilder.gsonDefault();
//        if(response.getStatusCode() != 200){
//            throw new BusinessException("列表请求错误：" + gson.toJson(response.getBody()));
//        }
//        Map<String, String> dict = new HashMap(){{
//            put("hpzlStr","号牌种类");
//            put("hphm", "号牌号码");
//            put("wfsj", "违法时间");
//            put("wfdz", "违法地点");
//            put("wfms", "违法行为");
//            put("cjjgmc", "采集单位");
//            put("fkje", "罚款金额");
//            put("wfjfs", "记分值");
//        }};
//        Map<String, String> item = new HashMap<>();;
//        for (String key : dict.keySet()){
//            item.put(dict.get(key), MapUtils.getValueByKeyPath(response.getBody(), "data." + key, "", String.class));
//        }
//        return item;
//    }
//
//
//    public int suriquery(String hphm, int page, String cookies, List<Map<String, String>> itemsList) throws IOException, InterruptedException {
//        String url = "https://sc.122.gov.cn/user/m/uservio/suriquery";
//        Response<Map> response = HttpClient.instance(
//                        Request.initJson(url)
//                                .setHeader("Host","sc.122.gov.cn")
//                                .setHeader("Origin","https://sc.122.gov.cn")
//                                .setHeader("Referer","https://sc.122.gov.cn/views/memfyy/violation.html")
//                                .setHeader("Sec-Ch-Ua","\"Not/A)Brand\";v=\"8\", \"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\"")
//                                .setHeader("Sec-Ch-Ua-Mobile","?0")
//                                .setHeader("Sec-Ch-Ua-Platform:","\"Windows\"")
//                                .setHeader("Sec-Fetch-Dest","empty")
//                                .setHeader("Sec-Fetch-Mode","cors")
//                                .setHeader("Sec-Fetch-Site","same-origin")
//                                .setHeader("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36")
//                                .setHeader("X-Requested-With", "XMLHttpRequest")
//                                .setHeader("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
//                                .setHeader("Cookie", cookies)
//                                .setMethod(Request.Method.Post)
//                                .setParam("startDate","20200105")
//                                .setParam("endDate","20240709")
//                                .setParam("hpzl","52")
//                                .setParam("hphm","川" + hphm)
//                                .setParam("page",page + "")
//                                .setParam("type","0")
//                )
//                .setRpClazz(Map.class)
//                .response();
//        System.out.println(url + "?"+ hphm + "," + page);
//        Gson gson = GsonBuilder.gsonDefault();
//        if(response.getStatusCode() != 200){
//            throw new BusinessException("列表请求错误：" + gson.toJson(response.getBody()));
//        }
//        Integer totalPages = MapUtils.getValueByKeyPath(response.getBody(),"data.totalPages", -1, Integer.class);
//        List<Map> content = MapUtils.getValueByKeyPath(response.getBody(),"data.content", null, List.class);
//        if(ValueUtils.isBlank(content)){
//            System.out.printf("没有数据了：" + hphm);
//            return 0;
//        }
//        for (Map item : content){
//            Integer isHandle = MapUtils.getInteger(item, "clbj", 0);
//            Integer isPay = MapUtils.getInteger(item, "jkbj", 0);
//            if(isHandle == 0 || isPay == 0){
//                this.querySurvielDetail(hphm, MapUtils.getString(item, "xh"), MapUtils.getString(item, "cjjg"), isHandle, isPay, cookies, itemsList);
//            }
//        }
//        return totalPages - page;
//    }
//    public void querySurvielDetail(String hphm, String xh, String cjjg, Integer isHandle, Integer isPay, String cookies, List<Map<String, String>> itemsList) throws IOException, InterruptedException {
//        Thread.sleep(5000);
//        String url = "https://sc.122.gov.cn/user/m/tsc/vio/querySurvielDetail";
//        Response<Map> response = HttpClient.instance(
//                        Request.initJson(url)
//                                .setHeader("Host","sc.122.gov.cn")
//                                .setHeader("Origin","https://sc.122.gov.cn")
//                                .setHeader("Referer","https://sc.122.gov.cn/views/memfyy/violation.html")
//                                .setHeader("Sec-Ch-Ua","\"Not/A)Brand\";v=\"8\", \"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\"")
//                                .setHeader("Sec-Ch-Ua-Mobile","?0")
//                                .setHeader("Sec-Ch-Ua-Platform:","\"Windows\"")
//                                .setHeader("Sec-Fetch-Dest","empty")
//                                .setHeader("Sec-Fetch-Mode","cors")
//                                .setHeader("Sec-Fetch-Site","same-origin")
//                                .setHeader("User-Agent","Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36")
//                                .setHeader("X-Requested-With", "XMLHttpRequest")
//                                .setHeader("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
//                                .setHeader("Cookie", cookies)
//                                .setMethod(Request.Method.Post)
//                                .setParam("hpzl","52")
//                                .setParam("hphm","川" + hphm)
//                                .setParam("xh", xh)
//                                .setParam("cjjg",cjjg)
//                )
//                .setRpClazz(Map.class)
//                .response();
//        System.out.println(url + "?" + hphm + "," + xh);
//        Gson gson = GsonBuilder.gsonDefault();
//        if(response.getStatusCode() != 200){
//            throw new BusinessException("列表请求错误：" + gson.toJson(response.getBody()));
//        }
//        Map<String, String> dict = new HashMap(){{
//            put("hpzlStr","号牌种类");
//            put("hphm", "号牌号码");
//            put("wfsj", "违法时间");
//            put("wfdz", "违法地点");
//            put("wfms", "违法行为");
//            put("cjjgmc", "采集单位");
//            put("fkje", "罚款金额");
//            put("wfjfs", "记分值");
//        }};
//        Map<String, String> item = new HashMap<>();
//        item.put("状态", (isHandle == 1 ? "已处理" : "未处理") + "|" + (isPay == 1 ? "已交款" : "未交款"));
//        for (String key : dict.keySet()){
//            item.put(dict.get(key), MapUtils.getValueByKeyPath(response.getBody(), "data." + key, "", String.class));
//        }
//        itemsList.add(item);
//    }

}
