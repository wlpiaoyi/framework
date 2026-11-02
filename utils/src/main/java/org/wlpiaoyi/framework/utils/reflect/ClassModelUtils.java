package org.wlpiaoyi.framework.utils.reflect;

import lombok.extern.slf4j.Slf4j;
import org.wlpiaoyi.framework.utils.ValueUtils;

import java.io.File;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.AnnotatedElement;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Objects;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * {@link ClassModel} 内部实现工具类，封装构造器匹配、成员收集与包扫描等逻辑。
 */
@Slf4j
final class ClassModelUtils {

    private ClassModelUtils() {
    }

    /**
     * 按构造参数匹配声明构造器：先按运行时类型精确查找，失败后再按可赋值类型（含包装类型与基本类型）匹配。
     *
     * @param clazz 目标类型
     * @param args  构造参数
     * @return 唯一匹配的声明构造器
     * @throws NoSuchMethodException 找不到或可匹配构造器不唯一时抛出
     */
    static <T> Constructor<T> findDeclaredConstructor(Class<T> clazz, Object[] args) throws NoSuchMethodException {
        Class<?>[] parameterTypes = new Class<?>[args.length];
        boolean hasNullArg = false;
        for (int i = 0; i < args.length; i++) {
            if (args[i] == null) {
                hasNullArg = true;
                parameterTypes[i] = Object.class;
            } else {
                parameterTypes[i] = args[i].getClass();
            }
        }
        if (!hasNullArg) {
            try {
                return clazz.getDeclaredConstructor(parameterTypes);
            } catch (NoSuchMethodException ignored) {
                // 可能是基本类型构造器，或形参是父类型，继续按可赋值匹配
            }
        }
        Constructor<T> matched = null;
        for (Constructor<?> constructor : clazz.getDeclaredConstructors()) {
            if (!isConstructorCompatible(constructor.getParameterTypes(), args)) {
                continue;
            }
            if (matched != null) {
                throw new NoSuchMethodException(clazz.getName() + " 存在多个可匹配的构造方法");
            }
            matched = (Constructor<T>) constructor;
        }
        if (matched == null) {
            throw new NoSuchMethodException(clazz.getName() + " 找不到对应参数的构造方法");
        }
        return matched;
    }

    /**
     * 收集类及其父类中声明的字段。
     *
     * @param clazz              起始类型
     * @param staticMember       {@code true} 仅静态字段，{@code false} 仅实例字段，{@code null} 全部字段
     * @param annotationClasses  指定时仅返回同时具备全部给定注解的字段；为空或未指定时返回全部
     */
    static List<Field> collectDeclaredFields(Class<?> clazz, Boolean staticMember,
                                             Class<? extends Annotation>[] annotationClasses) {
        Objects.requireNonNull(clazz, "clazz");
        List<Field> result = new ArrayList<>();
        Class<?> current = clazz;
        if (annotationClasses == null || annotationClasses.length == 0){
            while (current != null && current != Object.class) {
                for (Field field : current.getDeclaredFields()) {
                    if (staticMember != null && Modifier.isStatic(field.getModifiers()) != staticMember) {
                        continue;
                    }
                    result.add(field);
                }
                current = current.getSuperclass();
            }
        } else {
            while (current != null && current != Object.class) {
                for (Field field : current.getDeclaredFields()) {
                    if (staticMember != null && Modifier.isStatic(field.getModifiers()) != staticMember) {
                        continue;
                    }
                    if (hasAllAnnotations(field, annotationClasses)) {
                        result.add(field);
                    }
                }
                current = current.getSuperclass();
            }
        }
        return result;
    }

    /**
     * 收集类及其父类中声明的方法，排除编译器生成的 bridge/synthetic 方法。
     *
     * @param clazz              起始类型
     * @param staticMember       {@code true} 仅静态方法，{@code false} 仅实例方法，{@code null} 全部方法
     * @param annotationClasses  指定时仅返回同时具备全部给定注解的方法；为空或未指定时返回全部
     */
    static List<Method> collectDeclaredMethods(Class<?> clazz, Boolean staticMember,
                                               Class<? extends Annotation>[] annotationClasses) {
        Objects.requireNonNull(clazz, "clazz");
        List<Method> result = new ArrayList<>();
        Class<?> current = clazz;
        if (annotationClasses == null || annotationClasses.length == 0) {
            while (current != null && current != Object.class) {
                for (Method method : current.getDeclaredMethods()) {
                    if (method.isSynthetic() || method.isBridge()) {
                        continue;
                    }
                    if (staticMember != null && Modifier.isStatic(method.getModifiers()) != staticMember) {
                        continue;
                    }
                    result.add(method);
                }
                current = current.getSuperclass();
            }
        } else {
            while (current != null && current != Object.class) {
                for (Method method : current.getDeclaredMethods()) {
                    if (method.isSynthetic() || method.isBridge()) {
                        continue;
                    }
                    if (staticMember != null && Modifier.isStatic(method.getModifiers()) != staticMember) {
                        continue;
                    }
                    if (hasAllAnnotations(method, annotationClasses)) {
                        result.add(method);
                    }
                }
                current = current.getSuperclass();
            }
        }
        return result;
    }

    /**
     * 解析用于类加载的 ClassLoader，优先使用当前线程上下文 ClassLoader。
     */
    static ClassLoader resolveClassLoader() {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader != null) {
            return classLoader;
        }
        return ClassModel.class.getClassLoader();
    }

    /**
     * 递归扫描文件系统目录，加载指定包下符合条件的实体类。
     *
     * @param directory         当前扫描目录
     * @param packageName       当前包名（点分隔）
     * @param annotationClasses 须同时具备的全部注解
     * @param result            匹配结果写入此列表
     */
    static void scanDirectory(File directory, String packageName, ClassLoader classLoader,
                              Class<? extends Annotation>[] annotationClasses, List<Class<?>> result) {
        File[] files = directory.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            if (file.isDirectory()) {
                scanDirectory(file, packageName + "." + file.getName(), classLoader, annotationClasses, result);
                continue;
            }
            String fileName = file.getName();
            if (!fileName.endsWith(".class") || fileName.contains("$")) {
                continue;
            }
            String className = packageName + "." + fileName.substring(0, fileName.length() - 6);
            addIfMatch(className, classLoader, annotationClasses, result);
        }
    }

    /**
     * 扫描 JAR（含 Spring Boot nested jar）内指定包路径下的类文件。
     *
     * @param url               JAR 资源 URL
     * @param packagePath       包路径（斜杠分隔）
     * @param packageName       包名（点分隔）
     * @param annotationClasses 须同时具备的全部注解
     * @param result            匹配结果写入此列表
     */
    static void scanJar(URL url, String packagePath, String packageName, ClassLoader classLoader,
                          Class<? extends Annotation>[] annotationClasses, List<Class<?>> result) throws IOException {
        JarScanTarget jarScanTarget = resolveJarScanTarget(url);
        String entryPrefix = jarScanTarget.entryPrefix();
        String prefix = entryPrefix + packagePath + "/";
        try (JarFile jarFile = new JarFile(jarScanTarget.jarFilePath())) {
            Enumeration<JarEntry> entries = jarFile.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!name.endsWith(".class") || name.contains("$")) {
                    continue;
                }
                if (!name.startsWith(prefix)) {
                    continue;
                }
                String classFilePath = name.substring(entryPrefix.length());
                if (!classFilePath.startsWith(packagePath + "/")) {
                    continue;
                }
                String className = classFilePath.substring(0, classFilePath.length() - 6).replace('/', '.');
                if (!className.startsWith(packageName + ".") && !className.equals(packageName)) {
                    continue;
                }
                addIfMatch(className, classLoader, annotationClasses, result);
            }
        }
    }

    /**
     * 将 file 协议 URL 转换为本地 {@link File}，兼容 URI 解析失败时的降级路径。
     */
    static File toFile(URL url) {
        try {
            return new File(url.toURI());
        } catch (URISyntaxException e) {
            return new File(URLDecoder.decode(url.getFile(), StandardCharsets.UTF_8));
        }
    }

    /**
     * 判断构造器形参类型与实参列表是否一一兼容。
     */
    private static boolean isConstructorCompatible(Class<?>[] parameterTypes, Object[] args) {
        if (parameterTypes.length != args.length) {
            return false;
        }
        for (int i = 0; i < parameterTypes.length; i++) {
            if (!isArgumentCompatible(parameterTypes[i], args[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判断单个实参是否可赋值给对应形参类型（含 null 与基本类型/包装类型互转）。
     */
    private static boolean isArgumentCompatible(Class<?> parameterType, Object arg) {
        if (arg == null) {
            return !parameterType.isPrimitive();
        }
        Class<?> argumentType = arg.getClass();
        if (parameterType.isAssignableFrom(argumentType)) {
            return true;
        }
        return parameterType.isPrimitive() && parameterType == wrapperToPrimitive(argumentType);
    }

    /**
     * 将包装类型映射为对应的基本类型；非包装类型返回 {@code null}。
     */
    private static Class<?> wrapperToPrimitive(Class<?> wrapperType) {
        if (wrapperType == Boolean.class) {
            return boolean.class;
        }
        if (wrapperType == Byte.class) {
            return byte.class;
        }
        if (wrapperType == Character.class) {
            return char.class;
        }
        if (wrapperType == Short.class) {
            return short.class;
        }
        if (wrapperType == Integer.class) {
            return int.class;
        }
        if (wrapperType == Long.class) {
            return long.class;
        }
        if (wrapperType == Float.class) {
            return float.class;
        }
        if (wrapperType == Double.class) {
            return double.class;
        }
        return null;
    }

    /**
     * 解析 JAR 扫描目标，兼容普通 jar 与 Spring Boot 3 nested jar。
     * <p>
     * Spring Boot 3 nested URL：{@code /path/app.jar/!BOOT-INF/classes}（分隔符为 {@code /!}）<br>
     * 传统 jar URL：{@code /path/app.jar!/org/pkg}（分隔符为 {@code !/}）
     * </p>
     */
    private static JarScanTarget resolveJarScanTarget(URL url) {
        String path = normalizeUrlPath(url);
        int nestedDelimiter = path.indexOf("/!");
        int jarDelimiter = path.indexOf("!/");

        String jarFilePath;
        String remainder = "";
        if (nestedDelimiter >= 0 && (jarDelimiter < 0 || nestedDelimiter < jarDelimiter)) {
            jarFilePath = path.substring(0, nestedDelimiter);
            remainder = path.substring(nestedDelimiter + 2);
        } else if (jarDelimiter >= 0) {
            jarFilePath = path.substring(0, jarDelimiter);
            remainder = path.substring(jarDelimiter + 2);
        } else {
            jarFilePath = path;
        }
        jarFilePath = normalizeJarFilePath(jarFilePath);

        String entryPrefix = "";
        if (remainder.startsWith("BOOT-INF/")) {
            int innerDelimiter = remainder.indexOf("!/");
            if (innerDelimiter >= 0) {
                entryPrefix = remainder.substring(0, innerDelimiter);
            } else {
                entryPrefix = remainder;
            }
            if (!entryPrefix.isEmpty() && !entryPrefix.endsWith("/")) {
                entryPrefix = entryPrefix + "/";
            }
        }
        return new JarScanTarget(jarFilePath, entryPrefix);
    }

    /**
     * 规范化 URL 路径：去除 jar/nested/file 协议前缀并 URL 解码。
     */
    private static String normalizeUrlPath(URL url) {
        String path = url.toExternalForm();
        if (path.startsWith("jar:")) {
            path = path.substring(4);
        }
        path = URLDecoder.decode(path, StandardCharsets.UTF_8);
        if (path.startsWith("nested:")) {
            path = path.substring("nested:".length());
        }
        if (path.startsWith("file:")) {
            path = path.substring(5);
        }
        return path;
    }

    /**
     * 规范化 JAR 文件路径：去除协议前缀、多余斜杠及 Windows 盘符前的多余 {@code /}。
     */
    private static String normalizeJarFilePath(String jarPath) {
        String normalizedPath = jarPath;
        if (normalizedPath.startsWith("nested:")) {
            normalizedPath = normalizedPath.substring("nested:".length());
        }
        if (normalizedPath.startsWith("file:")) {
            normalizedPath = normalizedPath.substring(5);
        }
        while (normalizedPath.startsWith("//")) {
            normalizedPath = normalizedPath.substring(1);
        }
        if (normalizedPath.length() > 2 && normalizedPath.charAt(0) == '/'
                && Character.isLetter(normalizedPath.charAt(1)) && normalizedPath.charAt(2) == ':') {
            normalizedPath = normalizedPath.substring(1);
        }
        return normalizedPath;
    }

    /**
     * 尝试加载类名对应的类型，若为实体类且具备全部指定注解则加入结果列表。
     * 跳过 package-info、module-info 及无法加载的类。
     */
    private static void addIfMatch(String className, ClassLoader classLoader,
                                   Class<? extends Annotation>[] annotationClasses, List<Class<?>> result) {
        if (className.endsWith(".package-info") || className.endsWith(".module-info")) {
            return;
        }
        try {
            Class<?> clazz = Class.forName(className, false, classLoader);
            if (!isEntityClass(clazz)) {
                return;
            }
            if (hasAllAnnotations(clazz, annotationClasses)) {
                result.add(clazz);
            }
        } catch (ClassNotFoundException | LinkageError ignored) {
            log.debug("无法加载类 {}", className);
        }
    }

    /**
     * 是否为可实例化的实体类（排除接口、抽象类、枚举、注解及匿名/合成类）。
     */
    private static boolean isEntityClass(Class<?> clazz) {
        int modifiers = clazz.getModifiers();
        return !clazz.isInterface()
                && !clazz.isAnnotation()
                && !clazz.isEnum()
                && !clazz.isAnonymousClass()
                && !clazz.isLocalClass()
                && !clazz.isSynthetic()
                && !Modifier.isAbstract(modifiers);
    }

    /**
     * 未指定注解时视为匹配；指定注解时须同时具备全部给定注解。
     */
    private static boolean hasAllAnnotations(AnnotatedElement element, Class<? extends Annotation>[] annotationClasses) {
        if (ValueUtils.isBlank(annotationClasses)) {
            return true;
        }
        for (Class<? extends Annotation> annotationClass : annotationClasses) {
            if (annotationClass == null) {
                continue;
            }
            if (!element.isAnnotationPresent(annotationClass)) {
                return false;
            }
        }
        return true;
    }

    /**
     * JAR 扫描目标
     *
     * @param jarFilePath 外层 jar 文件路径
     * @param entryPrefix jar 内条目前缀（如 BOOT-INF/classes/）
     */
    private record JarScanTarget(String jarFilePath, String entryPrefix) {
    }

}
