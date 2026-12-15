import { createContext, useContext } from 'react';
import type { ReactNode } from 'react';

/**
 * 顶栏右侧控件的容器由 Layout 提供内容、PageHeader 负责摆放。
 * 这样页面组件不必自己读取鉴权上下文，独立渲染页面测试也无需补 mock。
 */
export const HeaderUtilitiesContext = createContext<ReactNode>(null);

export function useHeaderUtilities(): ReactNode {
  return useContext(HeaderUtilitiesContext);
}
