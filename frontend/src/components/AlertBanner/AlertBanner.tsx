import { useState } from 'react';
import { Alert } from '../../types/transit.types';
import { alertBg, alertIcon, severityBadge } from '../../utils/formatters';

interface Props {
  alerts: Alert[];
}

export default function AlertBanner({ alerts }: Props) {
  const [expanded, setExpanded] = useState(false);

  if (alerts.length === 0) return null;

  return (
    <div className="bg-white rounded-2xl border border-gray-100 shadow-sm overflow-hidden">
      {/* Header with count + toggle */}
      <button
        onClick={() => setExpanded(!expanded)}
        className="w-full flex items-center justify-between px-4 py-3 hover:bg-gray-50 transition-colors"
      >
        <div className="flex items-center gap-2">
          <span className="text-lg">⚠️</span>
          <span className="text-sm font-semibold text-gray-800">Service Alerts</span>
          <span className="bg-red-100 text-red-700 text-xs font-bold px-2 py-0.5 rounded-full">
            {alerts.length}
          </span>
        </div>
        <svg
          className={`w-4 h-4 text-gray-400 transition-transform ${expanded ? 'rotate-180' : ''}`}
          fill="none" stroke="currentColor" viewBox="0 0 24 24"
        >
          <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M19 9l-7 7-7-7" />
        </svg>
      </button>

      {/* Scrollable alert list */}
      {expanded && (
        <div className="max-h-48 overflow-y-auto border-t border-gray-100 px-4 py-2 space-y-2">
          {alerts.map((alert, i) => (
            <div
              key={i}
              className={`flex items-start gap-3 p-3 rounded-lg border-l-4 ${alertBg(alert.type)}`}
            >
              <span className="text-base flex-shrink-0 mt-0.5">{alertIcon(alert.type)}</span>
              <p className="text-xs text-gray-700 flex-1 min-w-0">{alert.message}</p>
              <span className={`text-[10px] font-semibold px-1.5 py-0.5 rounded-full flex-shrink-0 ${severityBadge(alert.severity)}`}>
                {alert.severity}
              </span>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}
