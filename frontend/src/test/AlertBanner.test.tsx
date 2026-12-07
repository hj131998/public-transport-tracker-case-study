import { render, screen, fireEvent } from '@testing-library/react';
import { describe, it, expect } from 'vitest';
import AlertBanner from '../components/AlertBanner/AlertBanner';
import { Alert } from '../types/transit.types';

const makeAlert = (overrides: Partial<Alert> = {}): Alert => ({
  type: 'DELAY',
  severity: 'HIGH',
  message: 'Significant delays - Plan accordingly',
  generatedAt: new Date().toISOString(),
  ...overrides,
});

/**
 * The banner is collapsed by default and reveals the alert list only after the
 * header is clicked, so content assertions expand it first to mirror real use.
 */
function renderExpanded(alerts: Alert[]) {
  const result = render(<AlertBanner alerts={alerts} />);
  fireEvent.click(screen.getByText('Service Alerts'));
  return result;
}

describe('AlertBanner', () => {
  it('renders nothing when alerts array is empty', () => {
    const { container } = render(<AlertBanner alerts={[]} />);
    expect(container.firstChild).toBeNull();
  });

  it('shows the alert count in the collapsed header', () => {
    render(<AlertBanner alerts={[makeAlert(), makeAlert()]} />);
    expect(screen.getByText('Service Alerts')).toBeInTheDocument();
    expect(screen.getByText('2')).toBeInTheDocument();
  });

  it('renders a delay alert with correct message when expanded', () => {
    renderExpanded([makeAlert()]);
    expect(screen.getByText('Significant delays - Plan accordingly')).toBeInTheDocument();
  });

  it('renders severity badge when expanded', () => {
    renderExpanded([makeAlert({ severity: 'HIGH' })]);
    expect(screen.getByText('HIGH')).toBeInTheDocument();
  });

  it('renders multiple alerts when expanded', () => {
    const alerts: Alert[] = [
      makeAlert({ type: 'DELAY', message: 'Delay alert' }),
      makeAlert({ type: 'CROWDING', message: 'Crowding alert', severity: 'MEDIUM' }),
    ];
    renderExpanded(alerts);
    expect(screen.getByText('Delay alert')).toBeInTheDocument();
    expect(screen.getByText('Crowding alert')).toBeInTheDocument();
  });

  it('renders disruption alert with correct icon when expanded', () => {
    renderExpanded([makeAlert({ type: 'DISRUPTION', message: 'Service disrupted' })]);
    expect(screen.getByText('🚨')).toBeInTheDocument();
  });

  it('renders weather alert when expanded', () => {
    renderExpanded([makeAlert({ type: 'WEATHER', message: 'Weather impact on schedule' })]);
    expect(screen.getByText('Weather impact on schedule')).toBeInTheDocument();
  });
});
