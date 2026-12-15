import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { ThemeContext } from '../../design-system/themeContext';
import { HeaderControls } from './HeaderControls';
import { HeaderUtilities } from './HeaderUtilities';
import { HeaderUtilitiesContext } from './headerUtilitiesContext';

describe('HeaderUtilities', () => {
  it('places injected controls into the top bar', () => {
    render(
      <HeaderUtilitiesContext.Provider value={<button type="button">control</button>}>
        <HeaderUtilities />
      </HeaderUtilitiesContext.Provider>,
    );
    expect(screen.getByTestId('header-utilities')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'control' })).toBeInTheDocument();
  });

  it('stays blank without injected controls', () => {
    const { container } = render(<HeaderUtilities />);
    expect(container).toBeEmptyDOMElement();
  });
});

describe('HeaderControls', () => {
  const renderControls = (summary: string, detail: string) => render(
    <ThemeContext.Provider
      value={{ preference: 'light', resolvedTheme: 'light', setPreference: vi.fn() }}
    >
      <HeaderControls summary={summary} detail={detail} />
    </ThemeContext.Provider>,
  );

  it('shows the theme label and control', () => {
    renderControls('', '');
    expect(screen.getByText('theme.label')).toBeInTheDocument();
    expect(screen.getByTestId('theme-toggle')).toBeInTheDocument();
  });

  it('renders the tenant and role read-only with full details on hover', () => {
    renderControls('tenant.readOnly', 'tenant.readOnlyDetail');
    const info = screen.getByTestId('header-tenant-info');
    expect(info).toHaveTextContent('tenant.readOnly');
    expect(info).toHaveAttribute('title', 'tenant.readOnlyDetail');
    expect(screen.queryByRole('combobox')).toBeNull();
    expect(info.textContent).not.toContain('password');
    expect(info.textContent).not.toContain('credential');
  });

  it('omits the metadata chip when there is no identity', () => {
    renderControls('', '');
    expect(screen.queryByTestId('header-tenant-info')).toBeNull();
  });
});
