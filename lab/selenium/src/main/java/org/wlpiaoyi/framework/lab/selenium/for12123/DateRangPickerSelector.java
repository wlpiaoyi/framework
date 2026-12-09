package org.wlpiaoyi.framework.lab.selenium.for12123;

import org.openqa.selenium.By;
import org.openqa.selenium.WebElement;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <p><b>{@code @author:}</b>         wlpiaoyi</p>
 * <p><b>{@code @description:}</b>
 * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
 * Element Plus 日期范围面板（el-date-range-picker）。
 * 面板左右各显示一个月，左页有「前一年 / 上个月」，右页有「后一年 / 下个月」。
 * 先点开始日期，再点结束日期，第二次点击后面板会关闭。
 * </div>
 * </p>
 * <p><b>{@code @date:}</b>           2026/12/8 16:07</p>
 * <p><b>{@code @version:}</b>       1.0</p>
 * <hr/>
 */
public class DateRangPickerSelector {

    /** 面板标题，例如「2026 年 12 月」 */
    private static final Pattern YEAR_MONTH = Pattern.compile("(\\d{4})\\s*年\\s*(\\d{1,2})\\s*月");
    /** 翻页上限，避免目标日期不可达时死循环 */
    private static final int MAX_NAV_STEPS = 240;

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 在已打开的日期范围面板上选择开始、结束日期
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>pickerEl</b>
     * {@link WebElement}
     * 可见的 el-date-range-picker 根节点
     * </p>
     *
     * <p><b>{@code @param}</b> <b>startDate</b>
     * {@link LocalDate}
     * 开始日期
     * </p>
     *
     * <p><b>{@code @param}</b> <b>endDate</b>
     * {@link LocalDate}
     * 结束日期。晚于开始日期时会先交换，保证先点较早的一天
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    public static void selectDateRange(WebElement pickerEl, LocalDate startDate, LocalDate endDate) {
        if (pickerEl == null || startDate == null || endDate == null) {
            throw new IllegalArgumentException("pickerEl、startDate、endDate 不能为空");
        }
        LocalDate from = startDate;
        LocalDate to = endDate;
        // 先点较早日期。第二次若点到更早的一天，部分版本会重新开始选择而不是收成区间
        if (from.isAfter(to)) {
            from = endDate;
            to = startDate;
        }
        selectDate(pickerEl, from);
        selectDate(pickerEl, to);
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 把目标日期所在月份翻到左页或右页，再点击对应日
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>pickerEl</b>
     * {@link WebElement}
     * 日期范围面板
     * </p>
     *
     * <p><b>{@code @param}</b> <b>date</b>
     * {@link LocalDate}
     * 要点击的日期
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static void selectDate(WebElement pickerEl, LocalDate date) {
        YearMonth target = YearMonth.from(date);
        for (int i = 0; i < MAX_NAV_STEPS; i++) {
            YearMonth left = readYearMonth(pickerEl, true);
            YearMonth right = readYearMonth(pickerEl, false);
            if (target.equals(left)) {
                clickDay(pickerEl, true, date.getDayOfMonth());
                return;
            }
            if (target.equals(right)) {
                clickDay(pickerEl, false, date.getDayOfMonth());
                return;
            }
            // 相距满 12 个月按年翻，否则按月翻。左右面板联动，点一次两侧一起移动
            if (target.isBefore(left)) {
                long months = ChronoUnit.MONTHS.between(target, left);
                clickNav(pickerEl, true, months >= 12);
            } else {
                long months = ChronoUnit.MONTHS.between(right, target);
                clickNav(pickerEl, false, months >= 12);
            }
        }
        throw new IllegalStateException("无法定位到日期: " + date);
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 点击翻页按钮，并等待左侧标题变化后再返回
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>pickerEl</b>
     * {@link WebElement}
     * 日期范围面板
     * </p>
     *
     * <p><b>{@code @param}</b> <b>backward</b>
     * {@link boolean}
     * true 向前翻（左页），false 向后翻（右页）
     * </p>
     *
     * <p><b>{@code @param}</b> <b>year</b>
     * {@link boolean}
     * true 翻年（d-arrow），false 翻月（arrow）
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static void clickNav(WebElement pickerEl, boolean backward, boolean year) {
        String side = backward ? "is-left" : "is-right";
        String btnClass = backward
                ? (year ? "d-arrow-left" : "arrow-left")
                : (year ? "d-arrow-right" : "arrow-right");
        WebElement button = pickerEl.findElement(By.cssSelector(
                ".el-date-range-picker__content." + side + " button." + btnClass));
        if (!button.isEnabled() || isDisabled(button)) {
            throw new IllegalStateException("日期超出面板可翻页范围");
        }
        String before = headerText(pickerEl, true);
        button.click();
        // Vue 重绘完成前标题不变，立刻再读会重复翻页
        waitHeaderChanged(pickerEl, before);
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 点击指定侧当月的某一天。跳过上月、下月补位格和禁用格
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>pickerEl</b>
     * {@link WebElement}
     * 日期范围面板
     * </p>
     *
     * <p><b>{@code @param}</b> <b>left</b>
     * {@link boolean}
     * true 点左页，false 点右页
     * </p>
     *
     * <p><b>{@code @param}</b> <b>dayOfMonth</b>
     * {@link int}
     * 日，1 到 31
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static void clickDay(WebElement pickerEl, boolean left, int dayOfMonth) {
        String side = left ? "is-left" : "is-right";
        WebElement panel = pickerEl.findElement(By.cssSelector(".el-date-range-picker__content." + side));
        List<WebElement> cells = panel.findElements(By.cssSelector("td.available"));
        String dayText = Integer.toString(dayOfMonth);
        for (WebElement cell : cells) {
            String cls = cell.getAttribute("class");
            // 补位日期数字会和当月重复，例如左页 12 月里也会出现 1
            if (cls != null && (cls.contains("prev-month") || cls.contains("next-month") || cls.contains("disabled"))) {
                continue;
            }
            if (!dayText.equals(cellText(cell))) {
                continue;
            }
            List<WebElement> inner = cell.findElements(By.cssSelector(".el-date-table-cell"));
            WebElement clickTarget = inner.isEmpty() ? cell : inner.get(0);
            clickTarget.click();
            sleep(200);
            return;
        }
        throw new IllegalStateException("未找到可选日期: " + dayOfMonth);
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 解析左页或右页标题中的年月
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>pickerEl</b>
     * {@link WebElement}
     * 日期范围面板
     * </p>
     *
     * <p><b>{@code @param}</b> <b>left</b>
     * {@link boolean}
     * true 读左页，false 读右页
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @return:}</b>{@link YearMonth}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static YearMonth readYearMonth(WebElement pickerEl, boolean left) {
        String text = headerText(pickerEl, left);
        Matcher matcher = YEAR_MONTH.matcher(text);
        if (!matcher.find()) {
            throw new IllegalStateException("无法解析日期面板标题: " + text);
        }
        return YearMonth.of(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)));
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 读取面板标题文本。getText 为空时改用 textContent
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>pickerEl</b>
     * {@link WebElement}
     * 日期范围面板
     * </p>
     *
     * <p><b>{@code @param}</b> <b>left</b>
     * {@link boolean}
     * true 读左页，false 读右页
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @return:}</b>{@link String}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static String headerText(WebElement pickerEl, boolean left) {
        String side = left ? "is-left" : "is-right";
        WebElement header = pickerEl.findElement(By.cssSelector(
                ".el-date-range-picker__content." + side + " .el-date-range-picker__header"));
        String text = header.getText();
        if (text == null || text.isBlank()) {
            text = header.getAttribute("textContent");
        }
        return text == null ? "" : text;
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 读取日期单元格上的日数字
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>cell</b>
     * {@link WebElement}
     * td 日期格
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @return:}</b>{@link String}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static String cellText(WebElement cell) {
        String text = cell.getText();
        if (text == null || text.isBlank()) {
            text = cell.getAttribute("textContent");
        }
        return text == null ? "" : text.trim();
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 翻页按钮是否已禁用
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>button</b>
     * {@link WebElement}
     * 翻年或翻月按钮
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @return:}</b>{@link boolean}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static boolean isDisabled(WebElement button) {
        String cls = button.getAttribute("class");
        if (cls != null && cls.contains("is-disabled")) {
            return true;
        }
        String disabled = button.getAttribute("disabled");
        return disabled != null && ("true".equalsIgnoreCase(disabled) || "disabled".equalsIgnoreCase(disabled));
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 等待左侧标题相对翻页前发生变化，最多 2 秒
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>pickerEl</b>
     * {@link WebElement}
     * 日期范围面板
     * </p>
     *
     * <p><b>{@code @param}</b> <b>before</b>
     * {@link String}
     * 翻页前的左侧标题
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static void waitHeaderChanged(WebElement pickerEl, String before) {
        long deadline = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < deadline) {
            if (!before.equals(headerText(pickerEl, true))) {
                return;
            }
            sleep(50);
        }
        throw new IllegalStateException("翻页后面板标题未变化: " + before);
    }

    /**
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; border: 1px solid #e74c3c; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 短暂等待面板渲染，中断时恢复中断标记并抛出
     * </div>
     * </p>
     *
     * <p><b>{@code @param}</b> <b>millis</b>
     * {@link long}
     * 等待毫秒数
     * </p>
     *
     * <p><b>{@code @date:}</b>2026/12/8 16:07</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     * <hr/>
     */
    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("日期选择被中断", e);
        }
    }
}
