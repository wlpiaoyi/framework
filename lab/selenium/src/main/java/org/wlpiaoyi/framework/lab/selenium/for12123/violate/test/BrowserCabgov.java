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
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.devtools.DevTools;
import org.openqa.selenium.devtools.v158.browser.Browser;
import org.openqa.selenium.devtools.v158.browser.model.DownloadProgress;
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
import java.io.OutputStream;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

@Slf4j
public class BrowserCabgov extends BrowserBase {

    public static final List<String> itemTypes = new ArrayList(){{
        add("未处理");
        add("未交款");
    }};

    /** 本次导出下载完成时，Chrome 回传的文件路径 */
    private final LinkedBlockingQueue<String> downloadedFilePaths = new LinkedBlockingQueue<>();
    private boolean downloadEventReady = false;

    public BrowserCabgov(int type){
        super(type);
    }


    public void runBiz(String[] args, List<Map<String, String>> itemsList, List<String> errorCarNos, List<String> noItemCarNos, List<String> unRunCarNos){
        unRunCarNos.clear();
        unRunCarNos.addAll(Arrays.asList(args));
        for(String arg : args){
            unRunCarNos.remove(arg);
            arg = arg.trim();
            log.info("BrowserCabgov.start for. 获取车牌号:{}", arg);
            try{
                if(this.getBrowser().isClosed()){
                    log.warn("BrowserCabgov.start 浏览器已关闭");
                    break;
                }
                this.browser.refresh();
                WebElementUtils.pauseRandom();
                List<Map<String, String>> items = this.search(arg);
                log.info("BrowserCabgov.start for try. 获取车牌号:{} {} <==================", arg, items.size());
                if(ValueUtils.isBlank(items)){
                    log.info("BrowserCabgov.start for continue. has no items not write data:{}", arg);
                    errorCarNos.add(arg);
                }else{
                    itemsList.addAll(items);
                }
            }catch (NullPointerException npe){
                log.error("BrowserCabgov.start for error. 浏览器已关闭:{}", arg, npe);
                break;
            }catch (Exception e){
                log.error("BrowserCabgov.start for error. 12123违章车牌号:{}", arg, e);
                noItemCarNos.add(arg);
            }
            writeExcel(itemsList, errorCarNos, noItemCarNos);
        }
    }

    @SneakyThrows
    public boolean start(){
        log.info("BrowserCabgov.start in. 启动浏览器");
        if(!super.start()) return false;
        WebElementUtils.pauseRandom(5000, 1000);
        this.openAndLogin();
        WebElementUtils.pauseRandom();
        String[] args = ReaderUtils.loadString(CONFIG_PATH + "/12123违章车牌号.txt", null).split("\n");
        log.info("BrowserCabgov.start prepare. args:{}", args);
        List<Map<String, String>> itemsList = new ArrayList<>();
        List<String> errorCarNos = new ArrayList<>();
        List<String> noItemCarNos = new ArrayList<>();
        List<String> unRunCarNos = new ArrayList<>();
        try{
            runBiz(args, itemsList, errorCarNos, noItemCarNos, unRunCarNos);
            if(this.browser.isClosed()){
                throw new BusinessException("浏览器已关闭");
            }
            int unDoNum = noItemCarNos.size();
            log.info("BrowserCabgov.doing check. {}/{}", unDoNum, args.length);
            if(Float.valueOf(unDoNum) / Float.valueOf(args.length) > 0.35){
                args = new String[unDoNum];
                for (int i = 0; i < noItemCarNos.size(); i++) {
                    args[i + errorCarNos.size()] = noItemCarNos.get(i);
                }
                noItemCarNos.clear();
                log.info("BrowserCabgov.agin alert. begin:{}", args);
                runBiz(args, itemsList, errorCarNos, noItemCarNos, unRunCarNos);
                log.info("BrowserCabgov.agin alert. end");
            }
            itemsList.clear();
        }finally {
            try{
                this.browser.quit();
            }catch (Exception e){};
            try{
                writeExcel(itemsList, errorCarNos, noItemCarNos);
            }catch (Exception e){}
            log.info("BrowserCabgov.start out");
        }
        return true;
    }


    @SneakyThrows
    public void writeExcel(List<Map<String, String>> itemsList, List<String> errorCarNos, List<String> noItemCarNos){
        log.info("BrowserCabgov.writeExcel in. 输出数据：itemsList.Size:{}", itemsList.size());
        String pathDateName = DateUtils.formatDate(new Date(), "YY年MM月dd日");
        String fileTimeName = DateUtils.formatDate(new Date(), "HHmmss");
        File dataPath = new File(DATA_PATH + "/" + pathDateName);
        if(!dataPath.exists())
            dataPath.mkdirs();
        if(itemsList.size() > 0){
            Gson gson = GsonBuilder.gsonDefault();
            WriterUtils.overwrite(new File(dataPath.getPath() + "/违法记录" + fileTimeName + ".txt"), gson.toJson(itemsList).getBytes());
            OutputStream os = new FileOutputStream(dataPath.getPath() + "/违法记录" + fileTimeName + ".xlsx");
            ExcelWriter.exportData(itemsList).write(os);
            os.flush();
            os.close();
        }
        if(ValueUtils.isNotBlank(errorCarNos)){
            log.info("BrowserCabgov.writeExcel error. 输出数据：警告-无违法记录:{}", ValueUtils.toString(errorCarNos));
            WriterUtils.overwrite(new File(dataPath.getPath() + "/警告-无违法记录-" + fileTimeName  + ".txt"), ValueUtils.toString(errorCarNos).getBytes());
        }
        if((ValueUtils.isNotBlank(noItemCarNos))){
            log.info("BrowserCabgov.writeExcel.noItem. 输出数据：异常-列表无数据:{}", ValueUtils.toString(noItemCarNos));
            WriterUtils.overwrite(new File(dataPath.getPath() + "/异常-列表无数据-" + fileTimeName  + ".txt"), ValueUtils.toString(noItemCarNos).toString().getBytes());
        }
        log.info("writeExcel.end. 输出数据：itemsList.Size:{}", itemsList.size());
    }

//    List<Map<String, String>> filterItem(String value){
//        log.info("BrowserCabgov.filterItem.start. 获取车牌号:{}", value);
//        List<Map<String, String>> itemsList = new ArrayList<>();
//        this.search(value);
//        int i = 30;
//        int pageTotal = 0;
//        int pageIndex = 0;
//        int itemTotal = 0;
//        while (i -- > 0){
//            if(this.browser.isClosed()){
//                throw new BusinessException("浏览器已关闭");
//            }
//            try {
//                Thread.sleep(1000);
//                AtomicReference<List<WebElement>> webElements = new AtomicReference<>();
//                AtomicReference<WebElement> webElement = new AtomicReference<>();
//                try{
//                    webElement.set(browser.getDriver().findElement(By.id("violationveh")));
//                    Thread.sleep(1000);
//                }catch (Exception e){
//                    log.warn("BrowserCabgov.filterItem.while. exception 车辆列表 ele:{}", "violationveh");
//                    continue;
//                }
//                if(webElement.get() == null){
//                    log.warn("BrowserCabgov.filterItem.while. not fund 车辆列表 ele:{}", "violationveh");
//                    continue;
//                }
//
//                try{
//                    WebElement dataNumEle = webElement.get().findElement(By.className("data-nums"));
//                    WebElement temp = dataNumEle.findElement(By.xpath("p/span"));
//                    pageTotal = Integer.parseInt(temp.getText());
//                    log.info("BrowserCabgov.filterItem.while. 获取车辆列表数据总数:{}", pageTotal);
//                }catch (Exception e){
//                    log.warn("BrowserCabgov.filterItem.while. not fund 车辆列表数据总数");
//                    pageTotal = -1;
//                }
//
//                try{
//                    webElements.set(webElement.get().findElements(By.xpath("table/tbody/tr")));
//                    Thread.sleep(1000);
//                }catch (Exception e){
//                    log.warn("BrowserCabgov.filterItem.while. not fund 车辆列表 ele.ex:{}", "table/tbody/tr");
//                    continue;
//                }
//
//                if(ValueUtils.isBlank(webElements)){
//                    log.warn("BrowserCabgov.filterItem.while. not fund 车辆列表 ele:{}", "table/tbody/tr");
//                    continue;
//                }
////                WebElement pageNextEle = null;
//                if(pageTotal < 1 || pageTotal > 10){
//                    AtomicReference<List<WebElement>> pageEles = new AtomicReference();
//                    AtomicReference<WebElement> pageELe = new AtomicReference<>();
//                    WebElementUtils.whileDo((times) -> {
//                        try{
//                            pageELe.set(browser.getDriver().findElement(By.id("mypagination1")));
//                            Thread.sleep(1000);
//                        }catch (Exception e){
//                            log.warn("BrowserCabgov.filterItem.while in pages error. 获取翻页控件异常", e);
//                            return false;
//                        }
//                        if(pageELe.get() == null){
//                            log.warn("BrowserCabgov.filterItem.while in pages error. 未获取翻页控件");
//                        }
//                        try{
//                            pageEles.set(pageELe.get().findElements(By.xpath("ul/li")));
//                            Thread.sleep(1000);
//                        }catch (Exception e){
//                            log.warn("BrowserCabgov.filterItem.while in pages warn. ele:ul/li", e);
//                            return false;
//                        }
//                        return true;
//                    }, 10);
//
//                    if(ValueUtils.isBlank(pageEles) || pageEles.get().size() <= 5){
//                        log.warn("BrowserCabgov.filterItem.while in pages warn. 获取翻页控件分页异常");
//                        continue;
//                    }
//                    int curPageNum = -1;
//                    for(WebElement ele : pageEles.get()){
//                        if("active".equals(ele.getAttribute("class"))){
//                            curPageNum = Integer.parseInt(ele.getText());
//                            break;
//                        }
//                    }
//                    if(curPageNum != pageIndex + 1){
//                        log.warn("BrowserCabgov.filterItem.while warn. 翻页拉取数据失败");
//                        continue;
//                    }
//                }
//                for(WebElement trEle : webElements.get()){
//                    itemTotal ++;
//                    List<WebElement> datas = trEle.findElements(By.xpath("td"));
//                    String plateNo = WebElementUtils.getValue(datas.get(0));
//                    if(!value.equals(plateNo.substring(1))){
//                        throw new BusinessException("车牌号不一致");
//                    }
//                    String items = "";
//                    for (WebElement data : datas){
//                        try{
//                            items += data.getText() + "|";
//                        }catch (Exception e){
//                            items += "|";
//                        }
//                    }
//                    {
//                        String dtype = datas.get(6).getText();
//                        if(!itemTypes.contains(dtype)){
//                            log.info("BrowserCabgov.filterItem.while. continue-{}.:{}", dtype, items);
//                            continue;
//                        }
//                        log.info("BrowserCabgov.filterItem.while. doing-{}.:{}", dtype, items);
//                    }
//
//                    Map<String, String> item;
//                    if(type == 0){
//                        try{
//                            Thread.sleep(500);
//                            log.info("BrowserCabgov.filterItem.while. click detail view.a.begin");
//                            WebElementUtils.click(browser, datas.get(7).findElement(By.xpath("a")));
//                            log.info("BrowserCabgov.filterItem.while. click detail view.a.end");
//                        }catch (Exception e){
//                            throw e;
//                        }
//                        Thread.sleep(2000);
//                        i = 30;
//                        item = this.getDetailInfo();
//                        item.put("状态", WebElementUtils.getValue(datas.get(4)) + "|" + WebElementUtils.getValue(datas.get(6)));
//                    }else{
//                        log.info("BrowserCabgov.filterItem.while. set list item begin");
//                        item = new HashMap<>();
//                        item.put("号牌号码", WebElementUtils.getValue(datas.get(0)));
//                        item.put("违法时间", WebElementUtils.getValue(datas.get(1)));
//                        item.put("违法地点", WebElementUtils.getValue(datas.get(2)));
//                        item.put("违法行为", WebElementUtils.getValue(datas.get(3)));
//                        item.put("采集单位", "");
//                        item.put("罚款金额", "");
//                        item.put("记分值", "");
//                        item.put("处理时间", WebElementUtils.getValue(datas.get(5)));
//                        item.put("状态", WebElementUtils.getValue(datas.get(4)) + "|" + WebElementUtils.getValue(datas.get(6)));
//                    }
//                    itemsList.add(item);
//                    log.info("BrowserCabgov.filterItem.while. set list item end:{}", item);
//                }
//
//                if(pageTotal < 1 || pageTotal > 10){
//                    WebElementUtils.whileDo((times) -> {
//                        if(this.browser.isClosed()){
//                            throw new BusinessException("浏览器已关闭");
//                        }
//                        try{
//                            webElement.set(browser.getDriver().findElement(By.id("mypagination1")));
//                            Thread.sleep(1000);
//                        }catch (Exception e){
//                            log.warn("BrowserCabgov.filterItem.while error. 获取翻页控件异常", e);
//                            return false;
//                        }
//                        if(webElement.get() == null){
//                            log.warn("BrowserCabgov.filterItem.while error. 未获取翻页控件");
//                            return false;
//                        }
//                        try{
//                            webElements.set(webElement.get().findElements(By.xpath("ul/li")));
//                            Thread.sleep(1000);
//                        }catch (Exception e){
//                            log.warn("BrowserCabgov.filterItem.while warn. ele:ul/li", e);
//                            return false;
//                        }
//                        return true;
//                    }, 10);
//
//
//                    if(ValueUtils.isBlank(webElements.get()) || webElements.get().size() <= 5){
//                        log.warn("BrowserCabgov.filterItem.while error. 获取翻页控件分页异常");
//                        break;
//                    }
//                    webElements.get().remove(0);
//                    webElements.get().remove(0);
//                    webElements.get().remove(webElements.get().size() - 1);
//                    webElements.get().remove(webElements.get().size() - 1);
//
//                    if(webElements.get().size() <= 1){
//                        break;
//                    }
//                    List<WebElement> removes = new ArrayList<>();
//                    for(WebElement ele : webElements.get()){
//                        removes.add(ele);
//                        if("active".equals(ele.getAttribute("class"))){
//                            log.info("BrowserCabgov.filterItem.while.while. 活动翻页控件分页");
//                            break;
//                        }
//                    }
//                    webElements.get().removeAll(removes);
//                    if(webElements.get().size() == 0){
//                        break;
//                    }
//                    log.info("BrowserCabgov.filterItem.while.click.start. next page");
//                    WebElementUtils.click(browser, webElements.get().get(0).findElement(By.xpath("a")));
//                    log.info("BrowserCabgov.filterItem.while.click.end. next page");
//                    pageIndex ++;
//                    Thread.sleep(2000);
//                }else{
//                    break;
//                }
//                i = 30;
//            }catch (BusinessException e){
//                log.warn("BrowserCabgov.filterItem.while warn. i:{}", i, e);
//            }catch (Exception e) {
//                log.error("BrowserCabgov.filterItem.while error. i:{}", i);
//                throw new RuntimeException(e);
//            }
//        }
//        if(pageTotal <= 0){
//            log.warn("BrowserCabgov.filterItem.while.end. alert pageTotal:{}", pageTotal);
//        }else if(pageTotal != itemTotal){
//            log.warn("BrowserCabgov.filterItem.while.end. alert pageTotal:{} != itemTotal:{}", pageTotal, itemTotal);
//        }else {
//            log.info("BrowserCabgov.filterItem.while.end. success pageTotal:{} == itemTotal:{}", pageTotal, itemTotal);
//        }
//        log.info("BrowserCabgov.filterItem.while.out. i:{}", i);
//        if(i <= 0){
//            throw new BusinessException("没有找到事故处理业务右上Tab");
//        }
//        return itemsList;
//    }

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

    void openAndLogin(){
        log.info("BrowserCabgov.openAndLogin in. 启动浏览器");
        String errorMsg = null;
        WebElementUtils.whileDo((times) -> goingToXJWFXXCX(), 10);
        log.info("BrowserCabgov.openAndLogin out. 启动浏览器");
    }

    List<Map<String, String>>  search(String text){
        this.checkValid();
        log.info("BrowserCabgov.search in. 搜索：{}", text);
        List<WebElement>  labelEles;
        WebElement cardBodyEl;
        {
            WebElementUtils.pauseRandom();
            var rootAppEle = this.browser.getDriver().findElement(By.id("app"));
            var qiankunChildEle = rootAppEle.findElement(By.id("qiankunChild"));
            var appEle = qiankunChildEle.findElement(By.id("app"));
            var children = WebElementUtils.getChildrenByTag(appEle, "div");
            children = WebElementUtils.getChildrenByClass(children.getFirst(), "el-card");
            cardBodyEl = WebElementUtils.getChildrenByClass(children.getFirst(), "el-card__body").getFirst();
            labelEles = WebElementUtils.getAllChildrenByClass(cardBodyEl, "el-form-item__label");
            log.info("BrowserCabgov.search.form. 已定位查询表单, 表单项数量:{}", labelEles.size());
        }
        {
            WebElementUtils.pauseRandom();
            var childDivEl = WebElementUtils.getDirectChildren(cardBodyEl).getFirst();
            var elRowEl = WebElementUtils.getDirectChildren(childDivEl).getLast();
            var elColEl = WebElementUtils.getDirectChildren(elRowEl).getLast();
            var itemEl = WebElementUtils.getDirectChildren(elColEl).getFirst();
            var contentEle = WebElementUtils.getChildrenByClass(itemEl, "el-form-item__content").getLast();
            // 点击重置按钮，清除输入内容
            log.info("BrowserCabgov.search.reset. 点击重置按钮，清除输入内容");
            WebElementUtils.click(this.browser, WebElementUtils.getChildrenByTag(contentEle, "button").getLast());
        }
        for (var labelEle : labelEles){
            WebElementUtils.pauseRandom();
            String label = WebElementUtils.getValue(labelEle);
            log.info("BrowserCabgov.search.label. 处理表单项:{}", label);
            var parentEle = WebElementUtils.getParentSafely(labelEle);
            var contentEles = WebElementUtils.getChildrenByClass(parentEle, "el-form-item__content");
            if ("号牌种类".equals(label)){
                //选择小型新能源汽车
                log.info("BrowserCabgov.search.plateType. 选择小型新能源汽车");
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
                log.info("BrowserCabgov.search.plateType. 可见下拉数量:{}/{}", displayNotNone.size(), poperEles.size());
                var dropdownEles = WebElementUtils.getAllChildrenByClass(displayNotNone.getFirst(), "el-select-dropdown__list");
                var liEles = WebElementUtils.getChildrenByTag(dropdownEles.getFirst(), "li");
                log.info("BrowserCabgov.search.plateType. 点击第4项, 选项数量:{}, 文本:{}", liEles.size(), WebElementUtils.getValue(liEles.get(3)));
                WebElementUtils.click(this.getBrowser(), liEles.get(3));
            }else if ("号牌号码".equals(label)){
                //输入车牌号
                log.info("BrowserCabgov.search.plateNo. 输入车牌号:{}", text);
                var elInputEl = WebElementUtils.getDirectChildren(contentEles.getFirst()).getLast();
                var inputEle = elInputEl.findElement(By.xpath("div/input"));
                WebElementUtils.setValue(inputEle, text);
                log.info("BrowserCabgov.search.plateNo. 车牌号已填入, 当前值:{}", WebElementUtils.getValue(inputEle));
            }else if ("违法时间".equals(label)){
                //选择时间：先点开输入框，再等弹出的日期范围面板出现
                log.info("BrowserCabgov.search.date. 选择时间：点开日期输入框");
                var dateContextEl = WebElementUtils.getDirectChildren(contentEles.getFirst()).getLast();
                WebElementUtils.click(this.browser, dateContextEl);
                WebElement dateRangeEl = null;
                // 页面上可能残留隐藏的 el-date-range-picker，只取当前可见的那个
                for (int n = 0; n < 10 && dateRangeEl == null; n++) {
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
                    log.info("BrowserCabgov.search.date. 查找可见日期面板, 第{}次, 面板总数:{}, 可见数:{}", n + 1, pickerEles.size(), visibleCount);
                }
                if (dateRangeEl == null) {
                    log.warn("BrowserCabgov.search.date. 未找到日期范围选择器");
                    throw new BusinessException("未找到日期范围选择器");
                }
                // 查询区间：今天往前 6 个月到今天
                LocalDate dateFrom = LocalDate.now().minusMonths(6);
                LocalDate dateTo = LocalDate.now();
                log.info("BrowserCabgov.search.date. 查询区间：{} 至 {}", dateFrom, dateTo);
                DateRangPickerSelector.selectDateRange(dateRangeEl, dateFrom, dateTo);
                log.info("BrowserCabgov.search.date. 日期区间已选择");
            }else if ("缴费状态".equals(label)){
                //选择缴费状态
                log.info("BrowserCabgov.search.payStatus. 选择缴费状态");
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
                log.info("BrowserCabgov.search.payStatus. 可见下拉数量:{}/{}", displayNotNone.size(), poperEles.size());
                var dropdownEles = WebElementUtils.getAllChildrenByClass(displayNotNone.getFirst(), "el-select-dropdown__list");
                var liEles = WebElementUtils.getChildrenByTag(dropdownEles.getFirst(), "li");
                log.info("BrowserCabgov.search.payStatus. 点击第2项, 选项数量:{}, 文本:{}", liEles.size(), WebElementUtils.getValue(liEles.get(1)));
                WebElementUtils.click(this.getBrowser(), liEles.get(1));
            }else{
                log.info("BrowserCabgov.search.label. 跳过表单项:{}", label);
            }
        }
        {
            var childDivEl = WebElementUtils.getDirectChildren(cardBodyEl).getFirst();
            var elRowEl = WebElementUtils.getDirectChildren(childDivEl).getLast();
            var elColEl = WebElementUtils.getDirectChildren(elRowEl).getLast();
            var itemEl = WebElementUtils.getDirectChildren(elColEl).getFirst();
            var contentEle = WebElementUtils.getChildrenByClass(itemEl, "el-form-item__content").getLast();
            // 点击搜索按钮，搜索输入内容
            log.info("BrowserCabgov.search.submit. 点击搜索按钮，搜索输入内容");
            WebElementUtils.click(this.browser, WebElementUtils.getChildrenByTag(contentEle, "button").getFirst());
        }
        int i = 20;
        boolean loaded = false;
        while (i-- > 0){
            WebElementUtils.pauseRandom();
            var children = WebElementUtils.getDirectChildren(cardBodyEl);
            log.info("BrowserCabgov.search.waitData. 等待数据加载完成, 剩余次数:{}, 子节点数:{}", i, children.size());
            if (children.size() >= 3){
                // 数据加载已经完成
                log.info("BrowserCabgov.search.waitData. 数据加载已经完成, 子节点数:{}", children.size());
                loaded = true;
                break;
            }
        }
        if (!loaded) {
            log.warn("BrowserCabgov.search.waitData. 等待数据加载超时");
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
            log.info("BrowserCabgov.search.export. 导出按钮已禁用, 没有数据, 车牌号:{}", text);
            return new ArrayList<>();
        }
        // 点击导出按钮。先打开下载完成事件，再点击，才能拿到这一次的文件路径
        log.info("BrowserCabgov.search.export. 点击导出按钮, 按钮文本:{}", WebElementUtils.getValue(exportBtn));
        enableDownloadFilePathEvent();
        this.downloadedFilePaths.clear();
        WebElementUtils.click(this.browser, exportBtn);
        String excelPath = waitDownloadedFilePath();
        log.info("BrowserCabgov.search out. 搜索：{}", text);
        File file = new File(excelPath);
        var res = readExportedExcel(file);
        file.delete();
        return res;
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 打开 Chrome 下载完成事件。行为保持 default，不改下载目录。
     * 下载完成时 Browser.downloadProgress 会带上这一次文件的 filePath。
     * </div>
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/9 17:59</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private void enableDownloadFilePathEvent() {
        if (this.downloadEventReady) {
            return;
        }
        ChromeDriver chromeDriver = (ChromeDriver) this.browser.getDriver();
        DevTools devTools = chromeDriver.getDevTools();
        devTools.createSessionIfThereIsNotOne();
        devTools.send(Browser.setDownloadBehavior(
                Browser.SetDownloadBehaviorBehavior.DEFAULT,
                Optional.empty(),
                Optional.empty(),
                Optional.of(true)));
        devTools.addListener(Browser.downloadWillBegin(), begin ->
                log.info("BrowserCabgov.search.export. 开始下载, 建议文件名:{}", begin.getSuggestedFilename()));
        devTools.addListener(Browser.downloadProgress(), progress -> {
            if (progress.getState() == DownloadProgress.State.COMPLETED) {
                String path = progress.getFilePath().orElse("");
                log.info("BrowserCabgov.search.export. 本次下载完成, 路径:{}", path);
                if (!path.isEmpty()) {
                    this.downloadedFilePaths.offer(path);
                }
            } else if (progress.getState() == DownloadProgress.State.CANCELED) {
                log.warn("BrowserCabgov.search.export. 本次下载已取消, guid:{}", progress.getGuid());
            }
        });
        this.downloadEventReady = true;
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 等待本次导出下载完成，返回 Chrome 回传的文件路径
     * </div>
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/9 17:59</p>
     * <p><b>{@code @return:}</b>{@link String}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private String waitDownloadedFilePath() {
        try {
            String path = this.downloadedFilePaths.poll(60, TimeUnit.SECONDS);
            if (path == null || path.isBlank()) {
                throw new BusinessException("未收到本次导出文件路径");
            }
            log.info("BrowserCabgov.search.export. 拿到本次下载路径:{}", path);
            return path;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BusinessException("等待导出文件被中断");
        }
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
        log.info("BrowserCabgov.search.export. 读取Excel:{}", file.getAbsolutePath());
        DataFormatter formatter = new DataFormatter();
        List<Map<String, String>> rows = new ArrayList<>();
        try (InputStream in = new FileInputStream(file);
             Workbook workbook = WorkbookFactory.create(in)) {
            if (workbook.getNumberOfSheets() == 0) {
                log.warn("BrowserCabgov.search.export. Excel没有工作表");
                return rows;
            }
            Sheet sheet = workbook.getSheetAt(0);
            int headerIndex = findHeaderRow(sheet, formatter);
            Row header = sheet.getRow(headerIndex);
            if (header == null) {
                log.warn("BrowserCabgov.search.export. Excel没有表头");
                return rows;
            }
            List<String> heads = new ArrayList<>();
            for (int c = 0; c < header.getLastCellNum(); c++) {
                heads.add(formatter.formatCellValue(header.getCell(c)).trim());
            }
            log.info("BrowserCabgov.search.export. 表头行:{}, 表头:{}", headerIndex + 1, heads);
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
        log.info("BrowserCabgov.search.export. Excel读取完成, 行数:{}, 数据:{}", rows.size(), GsonBuilder.gsonDefault().toJson(rows));
        return rows;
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
            log.error("BrowserCabgov.checkValid 获取时间选择器异常", e);
            System.exit(0);
        }
    }

    @SneakyThrows
    Map<String, String> getDetailInfo() {
        log.info("BrowserCabgov.getDetailInfo in.");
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
                        log.warn("BrowserCabgov.getDetailInfo while. not fund 查看详情 ele:modal-body");
                        continue;
                    }

                    try{
                        webElement = webElement.findElement(By.className("xqInfo"));
                    }catch (Exception e){}
                    if(webElement == null){
                        log.warn("BrowserCabgov.getDetailInfo while. not fund 查看详情 ele:xqInfo");
                        continue;
                    }
                    try{
                        webElements = webElement.findElements(By.xpath("form/div"));
                    }catch (Exception e){}
                    if(ValueUtils.isBlank(webElements) || webElements.size() < 1){
                        log.warn("BrowserCabgov.getDetailInfo while. not fund 查看详情 ele:form/div");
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
                                log.info("BrowserCabgov.getDetailInfo while. charles data field null, waiting ==================");
                                isGoon = true;
                                break;
                            }
                            data.put(name, value);
                        }
                        if(isGoon){
                            Thread.sleep(1000);
                            continue;
                        }
                        log.info("BrowserCabgov.getDetailInfo while. charles data success:{}", GsonBuilder.gsonDefault().toJson(data));
                        itemMap.putAll(data);
                        break;
                    }
                    errorMsg = null;
                    break;
                } catch (InterruptedException e) {
                    log.warn("BrowserCabgov.getDetailInfo while error. i:{}", i);
                    throw new RuntimeException(e);
                }
            }
            log.info("BrowserCabgov.getDetailInfo out. {}", itemMap);
            if(i <= 0){
                throw new BusinessException("没有找到事故处理业务右上Tab");
            }
            if(ValueUtils.isNotBlank(errorMsg)){
                throw new BusinessException(errorMsg);
            }
            return itemMap;
        }finally {
            log.info("BrowserCabgov.getDetailInfo click.start 查看详情: close");
            WebElement webElement = browser.getDriver().findElement(By.id("view"));
            WebElementUtils.click(browser, webElement.findElement(By.id("bind_close")));
            log.info("=BrowserCabgov.getDetailInfo click.end 查看详情: close");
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
