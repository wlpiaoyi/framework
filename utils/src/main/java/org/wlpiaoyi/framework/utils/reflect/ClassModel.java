package org.wlpiaoyi.framework.utils.reflect;


import org.wlpiaoyi.framework.utils.ValueUtils;
import org.wlpiaoyi.framework.utils.exception.SystemException;

import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;

public class ClassModel {

    /**
     * <p><b>{@code @description:}</b>
     * TODO
     * </p>
     *
     * <p><b>@param</b> <b>classPath</b>
     * {@link String}
     * </p>
     *
     * <p><b>{@code @date:}</b>2024/9/26 17:14</p>
     * <p><b>{@code @return:}</b>{@link Class<?>}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     */
    public static Class<?> getClass(String classPath) throws ClassNotFoundException {
        return Class.forName(classPath);
    }

    /**
     * <p><b>{@code @description:}</b>
     * 根据指定的 class ， 实例化一个对象，根据构造参数来实例化
     * </p>
     *
     * <p><b>@param</b> <b>clazz</b>
     * {@link Class<T>}
     * </p>
     *
     * <p><b>@param</b> <b>initargs</b>
     * {@link Object...}
     * </p>
     *
     * <p><b>{@code @date:}</b>2024/9/26 17:20</p>
     * <p><b>{@code @return:}</b>{@link T}</p>
     * <p><b>{@code @author:}</b>wlpiaoyi</p>
     */
    public static <T> T newInstance(Class<T> clazz, Object ... initArgs) {
        try {
            Object[] args = initArgs == null ? new Object[0] : initArgs;
            Constructor<T> constructor = ClassModelUtils.findDeclaredConstructor(clazz, args);
            constructor.setAccessible(true);
            return constructor.newInstance(args);
        } catch (InstantiationException | IllegalAccessException | InvocationTargetException | NoSuchMethodException e) {
            throw new SystemException("实例化对象时出现错误,请尝试给 %s 添加当前构参的构造方法", e, clazz.getName());
        }
    }

    /**
     * <p><b>{@code @author:}</b>         wlpiaoyi</p>
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 获取类声明的字段列表（含父类，包含实例字段与静态字段）。
     * 未指定注解时返回全部字段；指定注解时仅返回同时标注了全部给定注解的字段。
     * </div>
     * </p>
     * <p><b>{@code @date:}</b>           2026/8/7 15:42</p>
     * <p><b>{@code @version:}</b>       1.0</p>
     * <hr/>
     */
    @SafeVarargs
    public static List<Field> getDeclaredFields(Class<?> clazz, Class<? extends Annotation>... annotationClasses) {
        return ClassModelUtils.collectDeclaredFields(clazz, null, annotationClasses);
    }

    /**
     * <p><b>{@code @author:}</b>         wlpiaoyi</p>
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 获取类声明的实例字段列表（含父类，不含静态字段）。
     * 未指定注解时返回全部实例字段；指定注解时仅返回同时标注了全部给定注解的实例字段。
     * </div>
     * </p>
     * <p><b>{@code @date:}</b>           2026/8/7 15:42</p>
     * <p><b>{@code @version:}</b>       1.0</p>
     * <hr/>
     */
    @SafeVarargs
    public static List<Field> getDeclaredInstanceFields(Class<?> clazz, Class<? extends Annotation>... annotationClasses) {
        return ClassModelUtils.collectDeclaredFields(clazz, false, annotationClasses);
    }

    /**
     * <p><b>{@code @author:}</b>         wlpiaoyi</p>
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 获取类声明的静态字段列表（含父类，不含实例字段）。
     * 未指定注解时返回全部静态字段；指定注解时仅返回同时标注了全部给定注解的静态字段。
     * </div>
     * </p>
     * <p><b>{@code @date:}</b>           2026/8/17 09:31</p>
     * <p><b>{@code @version:}</b>       1.0</p>
     * <hr/>
     */
    @SafeVarargs
    public static List<Field> getDeclaredStaticFields(Class<?> clazz, Class<? extends Annotation>... annotationClasses) {
        return ClassModelUtils.collectDeclaredFields(clazz, true, annotationClasses);
    }

    /**
     * <p><b>{@code @author:}</b>         wlpiaoyi</p>
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 获取类声明的方法列表（含父类，包含实例方法与静态方法，排除 bridge/synthetic）。
     * 未指定注解时返回全部方法；指定注解时仅返回同时标注了全部给定注解的方法。
     * </div>
     * </p>
     * <p><b>{@code @date:}</b>           2026/8/17 09:39</p>
     * <p><b>{@code @version:}</b>       1.0</p>
     * <hr/>
     */
    @SafeVarargs
    public static List<Method> getDeclaredMethods(Class<?> clazz, Class<? extends Annotation>... annotationClasses) {
        return ClassModelUtils.collectDeclaredMethods(clazz, null, annotationClasses);
    }

    /**
     * <p><b>{@code @author:}</b>         wlpiaoyi</p>
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 获取类声明的实例方法列表（含父类，不含静态方法，排除 bridge/synthetic）。
     * 未指定注解时返回全部实例方法；指定注解时仅返回同时标注了全部给定注解的实例方法。
     * </div>
     * </p>
     * <p><b>{@code @date:}</b>           2026/8/11 17:31</p>
     * <p><b>{@code @version:}</b>       1.0</p>
     * <hr/>
     */
    @SafeVarargs
    public static List<Method> getDeclaredInstanceMethods(Class<?> clazz, Class<? extends Annotation>... annotationClasses) {
        return ClassModelUtils.collectDeclaredMethods(clazz, false, annotationClasses);
    }

    /**
     * <p><b>{@code @author:}</b>         wlpiaoyi</p>
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 获取类声明的静态方法列表（含父类，不含实例方法，排除 bridge/synthetic）。
     * 未指定注解时返回全部静态方法；指定注解时仅返回同时标注了全部给定注解的静态方法。
     * </div>
     * </p>
     * <p><b>{@code @date:}</b>           2026/8/17 09:31</p>
     * <p><b>{@code @version:}</b>       1.0</p>
     * <hr/>
     */
    @SafeVarargs
    public static List<Method> getDeclaredStaticMethods(Class<?> clazz, Class<? extends Annotation>... annotationClasses) {
        return ClassModelUtils.collectDeclaredMethods(clazz, true, annotationClasses);
    }

    /**
     * <p><b>{@code @author:}</b>         wlpiaoyi</p>
     * <p><b>{@code @description:}</b>
     * <div style='border-radius: 12px; padding: 5px; margin-left: 5px; margin-bottom: 5px;'>
     * 扫描指定包及其子包，返回同时标注了全部给定注解的实体类。
     * 排除接口、抽象类、枚举、注解类型及内部类；未指定注解时返回空列表。
     * </div>
     * </p>
     * <p><b>{@code @date:}</b>           2026/8/17 09:22</p>
     * <p><b>{@code @version:}</b>       1.0</p>
     * <hr/>
     */
    @SafeVarargs
    public static List<Class<?>> scanClasses(String packageName, Class<? extends Annotation>... annotationClasses) {
        Objects.requireNonNull(packageName, "packageName");
        if (ValueUtils.isBlank(packageName) || ValueUtils.isBlank(annotationClasses)) {
            return new ArrayList<>();
        }
        String packagePath = packageName.replace('.', '/');
        ClassLoader classLoader = ClassModelUtils.resolveClassLoader();
        List<Class<?>> result = new ArrayList<>();
        try {
            Enumeration<URL> resources = classLoader.getResources(packagePath);
            while (resources.hasMoreElements()) {
                URL url = resources.nextElement();
                String protocol = url.getProtocol();
                if ("file".equals(protocol)) {
                    ClassModelUtils.scanDirectory(ClassModelUtils.toFile(url), packageName, classLoader, annotationClasses, result);
                } else if ("jar".equals(protocol) || "nested".equals(protocol)) {
                    ClassModelUtils.scanJar(url, packagePath, packageName, classLoader, annotationClasses, result);
                }
            }
        } catch (IOException e) {
            throw new SystemException("扫描包 %s 时出现错误", e, packageName);
        }
        return result;
    }

}
