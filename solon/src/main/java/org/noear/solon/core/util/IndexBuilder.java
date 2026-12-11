/*
 * Copyright 2017-2025 noear.org and authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.noear.solon.core.util;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.noear.eggg.ClassEggg;
import org.noear.eggg.ConstrEggg;
import org.noear.eggg.FieldEggg;
import org.noear.eggg.ParamEggg;
import org.noear.solon.annotation.Inject;
import org.noear.solon.lang.Internal;

/**
 * 顺序位构建器（构建类的依赖顺序）
 *
 * @author cym1102
 * @since 1.6
 */
@Internal
public class IndexBuilder {
	private final Map<String, Integer> map = new HashMap<>();
	private final ArrayList<String> classStack = new ArrayList<>();

	/**
	 * 获取bean的初始化index
	 *
	 * @param clazz bean类
	 * @return 顺序index
	 */
	public int buildIndex(Class<?> clazz) {
		return buildIndexDo(clazz, true);
	}

	/**
	 * 获取bean的初始化index
	 *
	 * @param clazz    bean类
	 * @param stackTop 是否为查找栈顶
	 * @return 顺序index
	 */
	private int buildIndexDo(Class<?> clazz, Boolean stackTop) {
		if (stackTop) {
			classStack.clear();

			if (isLoopRelate(clazz, clazz.getName())) {
				String link = "";
				for (int i = 0; i < classStack.size(); i++) {
					link += classStack.get(i);
					if (i != classStack.size() - 1) {
						link += " -> ";
					}
				}


				throw new IllegalStateException("Lifecycle does not support dependency loops: " + link);
			}
		}

		if (map.get(clazz.getName()) != null) {
			return map.get(clazz.getName());
		} else {
			// 找到他的依赖类
			List<Class<?>> clazzList = findRelateClass(clazz);

			// 没有依赖类, 直接返回0
			if (clazzList.size() == 0) {
				map.put(clazz.getName(), 0);
				return 0;
			}

			// 找到依赖类中最大的index
			Integer maxIndex = null;
			for (Class<?> clazzRelate : clazzList) {
				// 避免进入死循环
				if (classStack.contains(clazzRelate.getName())) {
					continue;
				} else {
					classStack.add(clazzRelate.getName());
				}

				int index = buildIndexDo(clazzRelate, false);

				if (maxIndex == null) {
					maxIndex = index;
				} else if (maxIndex < index) {
					maxIndex = index;
				}
			}

			if (maxIndex == null) {
				maxIndex = 0;
			}

			// 返回maxIndex + 1
			map.put(clazz.getName(), maxIndex + 1);
			return maxIndex + 1;
		}
	}

	/**
	 * 寻找依赖类
	 *
	 * <p>包含：</p>
	 * <ul>
	 *     <li>本类及父类声明的 {@link Inject} 字段（父类字段同样会被注入，需建立依赖关系）</li>
	 *     <li>构造方法参数（构造器注入的依赖）</li>
	 * </ul>
	 *
	 * @param clazz
	 * @return 依赖类集合
	 */
	private List<Class<?>> findRelateClass(Class<?> clazz) {
		List<Class<?>> clazzList = new ArrayList<>();

		//1.字段注入（含父类字段）
		ClassEggg clzEggg = EgggUtil.getClassEggg(clazz);

		for (FieldEggg fieldEggg : clzEggg.getAllFieldEgggs()) {
			Inject inject = getInject(fieldEggg.getAnnotations());
			if (inject == null) {
				continue;
			}

			if (inject.value().contains("${")) {
				//注入的是参数, 略过
				continue;
			}

			Class<?> fieldType = fieldEggg.getType();
			if (fieldType == null || clazz.equals(fieldType)) {
				//自己注入自己，略过
				continue;
			}

			clazzList.add(fieldType);
		}

		//2.构造器注入
		ConstrEggg creator = clzEggg.getCreator();
		if (creator != null) {
			for (ParamEggg paramEggg : creator.getParamEgggAry()) {
				Inject inject = getInject(paramEggg.getAnnotations());
				if (inject != null && inject.value().contains("${")) {
					//注入的是参数, 略过
					continue;
				}

				Class<?> paramType = paramEggg.getType();
				if (paramType == null || paramType.isPrimitive() || paramType.isArray()) {
					continue;
				}

				if (paramType.isAssignableFrom(clazz)) {
					//自己注入自己（含注入自身实现的接口），略过
					continue;
				}

				if (isJdkType(paramType)) {
					//jdk类型，不参与依赖排序
					continue;
				}

				clazzList.add(paramType);
			}
		}

		return clazzList;
	}

	/**
	 * 获取 Inject 注解（没则返回 null）
	 */
	private static Inject getInject(Annotation[] annotations) {
		if (annotations == null) {
			return null;
		}

		for (Annotation an : annotations) {
			if (an instanceof Inject) {
				return (Inject) an;
			}
		}

		return null;
	}

	/**
	 * 是否为 jdk 类型（不参与依赖排序）
	 */
	private static boolean isJdkType(Class<?> clazz) {
		String name = clazz.getName();
		return name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("jdk.") || name.startsWith("sun.");
	}

	/**
	 * 检查是否循环依赖
	 *
	 * @param clazz
	 * @return 是否循环依赖
	 */
	private boolean isLoopRelate(Class<?> clazz, String topName) {
		if (classStack.contains(clazz.getName())) {
			return false;
		}

		classStack.add(clazz.getName()); // 入栈

		//寻找依赖类
		List<Class<?>> clazzList = findRelateClass(clazz);

		for (Class<?> clazzRelate : clazzList) {
			if (clazzRelate.getName().equals(topName)) {
				classStack.add(clazzRelate.getName()); // 入栈
				return true;
			}
		}

		for (Class<?> clazzRelate : clazzList) {
			if (isLoopRelate(clazzRelate, topName)) {
				return true;
			}
		}

		classStack.remove(clazz.getName()); // 出栈
		return false;
	}
}
