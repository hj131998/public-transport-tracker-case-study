import { useState, useEffect, FormEvent } from 'react';
import axios from 'axios';
import { MapContainer, TileLayer, Marker, Popup, Polyline } from 'react-leaflet';
import L from 'leaflet';

const API_BASE = import.meta.env.VITE_API_BASE_URL ?? '/api/v1';

interface StopResult {
  stopId: string;
  name: string;
  lat: number;
  lon: number;
}

interface RouteOption {
  type: string;
  transfers: number;
  routeId: string;
  routeName: string;
  mode: string;
  originStop: string;
  destStop: string;
  transferStop: string | null;
  originLat: number;
  originLon: number;
  destLat: number;
  destLon: number;
  transferLat: number;
  transferLon: number;
  travelMinutes: number;
  liveDelayMinutes: number;
  disrupted: boolean;
  score: number;
}

function useStopSearch(query: string) {
  const [results, setResults] = useState<StopResult[]>([]);
  useEffect(() => {
    if (query.length < 2) { setResults([]); return; }
    const timer = setTimeout(async () => {
      try {
        const res = await axios.get(`${API_BASE}/stops/search`, { params: { q: query, limit: 8 } });
        setResults(res.data);
      } catch { setResults([]); }
    }, 300);
    return () => clearTimeout(timer);
  }, [query]);
  return results;
}

export default function RoutePlannerPage() {
  const [fromQuery, setFromQuery] = useState('');
  const [toQuery, setToQuery] = useState('');
  const [fromStop, setFromStop] = useState<StopResult | null>(null);
  const [toStop, setToStop] = useState<StopResult | null>(null);
  const [showFromDropdown, setShowFromDropdown] = useState(false);
  const [showToDropdown, setShowToDropdown] = useState(false);
  const [options, setOptions] = useState<RouteOption[]>([]);
  const [selectedOption, setSelectedOption] = useState<RouteOption | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const fromResults = useStopSearch(fromQuery);
  const toResults = useStopSearch(toQuery);

  const handlePlan = async (e: FormEvent) => {
    e.preventDefault();
    if (!fromStop || !toStop) return;
    setLoading(true);
    setError(null);
    try {
      const res = await axios.get(`${API_BASE}/planner/plan`, {
        params: { fromStopId: fromStop.stopId, toStopId: toStop.stopId }
      });
      setOptions(res.data);
    } catch (err) {
      setError((err as Error).message ?? 'Failed to plan route');
    } finally {
      setLoading(false);
    }
  };

  const swap = () => {
    const tmpQuery = fromQuery;
    const tmpStop = fromStop;
    setFromQuery(toQuery);
    setFromStop(toStop);
    setToQuery(tmpQuery);
    setToStop(tmpStop);
    setOptions([]);
  };

  return (
    <div className="max-w-2xl mx-auto px-4 sm:px-6 py-8 space-y-6">
      <div>
        <h1 className="text-2xl font-bold text-gray-900">Route Planner</h1>
        <p className="text-sm text-gray-500 mt-0.5">Find the best transit route between two stops</p>
      </div>

      {/* Form */}
      <div className="bg-white rounded-2xl border border-gray-100 p-6 shadow-sm">
        <form onSubmit={handlePlan} className="space-y-4">
          {/* From */}
          <div className="relative">
            <label className="block text-xs font-medium text-gray-500 mb-1">From</label>
            <div className="relative">
              <span className="absolute left-3 top-1/2 -translate-y-1/2 text-green-500 text-lg">●</span>
              <input
                value={fromQuery}
                onChange={(e) => { setFromQuery(e.target.value); setFromStop(null); setShowFromDropdown(true); }}
                onFocus={() => setShowFromDropdown(true)}
                placeholder="Search origin stop…"
                className="w-full border border-gray-200 rounded-lg pl-9 pr-3 py-2.5 text-sm focus:outline-none focus:ring-2 focus:ring-brand-500 bg-gray-50"
              />
              {fromStop && <span className="absolute right-3 top-1/2 -translate-y-1/2 text-green-600 text-xs">✓</span>}
            </div>
            {showFromDropdown && fromResults.length > 0 && !fromStop && (
              <DropdownList results={fromResults} onSelect={(s) => { setFromStop(s); setFromQuery(s.name); setShowFromDropdown(false); }} />
            )}
          </div>

          {/* Swap button */}
          <div className="flex justify-center">
            <button type="button" onClick={swap}
              className="bg-white border border-gray-200 rounded-full p-2 hover:bg-gray-50 shadow-sm transition-colors">
              <svg className="w-4 h-4 text-gray-500" fill="none" stroke="currentColor" viewBox="0 0 24 24">
                <path strokeLinecap="round" strokeLinejoin="round" strokeWidth={2} d="M7 16V4m0 0L3 8m4-4l4 4m6 0v12m0 0l4-4m-4 4l-4-4" />
              </svg>
            </button>
          </div>

          {/* To */}
          <div className="relative">
            <label className="block text-xs font-medium text-gray-500 mb-1">To</label>
            <div className="relative">
              <span className="absolute left-3 top-1/2 -translate-y-1/2 text-red-500 text-lg">●</span>
              <input
                value={toQuery}
                onChange={(e) => { setToQuery(e.target.value); setToStop(null); setShowToDropdown(true); }}
                onFocus={() => setShowToDropdown(true)}
                placeholder="Search destination stop…"
                className="w-full border border-gray-200 rounded-lg pl-9 pr-3 py-2.5 text-sm focus:outline-none focus:ring-2 focus:ring-brand-500 bg-gray-50"
              />
              {toStop && <span className="absolute right-3 top-1/2 -translate-y-1/2 text-green-600 text-xs">✓</span>}
            </div>
            {showToDropdown && toResults.length > 0 && !toStop && (
              <DropdownList results={toResults} onSelect={(s) => { setToStop(s); setToQuery(s.name); setShowToDropdown(false); }} />
            )}
          </div>

          <button type="submit" disabled={!fromStop || !toStop || loading}
            className="w-full bg-brand-600 hover:bg-brand-700 disabled:bg-gray-300 text-white font-semibold py-2.5 rounded-lg transition-colors text-sm">
            {loading ? 'Planning…' : 'Find Routes'}
          </button>
        </form>
      </div>

      {error && (
        <div className="bg-red-50 border border-red-200 rounded-xl p-4 text-sm text-red-700">⚠ {error}</div>
      )}

      {/* Results */}
      {options.length > 0 && (
        <div className="space-y-3">
          <h2 className="text-lg font-semibold text-gray-800">
            {options.length} route{options.length > 1 ? 's' : ''} found
          </h2>
          {options.map((opt, i) => (
            <div key={i} onClick={() => setSelectedOption(opt)} className="cursor-pointer">
              <RouteOptionCard option={opt} rank={i + 1} selected={selectedOption === opt} />
            </div>
          ))}
        </div>
      )}

      {/* Route Map */}
      {selectedOption && selectedOption.originLat !== 0 && (
        <RouteMapView option={selectedOption} />
      )}

      {options.length === 0 && fromStop && toStop && !loading && !error && (
        <div className="text-center py-10 text-gray-400">
          <span className="text-4xl block mb-3">🗺️</span>
          <p>No routes found between these stops</p>
        </div>
      )}
    </div>
  );
}

// ─── Sub-components ──────────────────────────────────────────────────────

function DropdownList({ results, onSelect }: { results: StopResult[]; onSelect: (s: StopResult) => void }) {
  return (
    <div className="absolute z-50 w-full mt-1 bg-white border border-gray-200 rounded-lg shadow-lg max-h-48 overflow-y-auto">
      {results.map((s) => (
        <button key={s.stopId} onClick={() => onSelect(s)}
          className="w-full text-left px-4 py-2 text-sm hover:bg-brand-50 border-b border-gray-50 last:border-0">
          <span className="font-medium text-gray-800">{s.name}</span>
          <span className="text-xs text-gray-400 ml-2">ID: {s.stopId}</span>
        </button>
      ))}
    </div>
  );
}

function RouteOptionCard({ option, rank, selected }: { option: RouteOption; rank: number; selected?: boolean }) {
  const isBest = rank === 1;
  return (
    <div className={`bg-white rounded-xl border p-4 transition-shadow hover:shadow-md ${
      selected ? 'border-brand-500 ring-2 ring-brand-200' : isBest ? 'border-brand-300 ring-1 ring-brand-100' : 'border-gray-100'
    }`}>
      <div className="flex items-center justify-between mb-2">
        <div className="flex items-center gap-2">
          {isBest && <span className="text-xs bg-brand-100 text-brand-700 px-2 py-0.5 rounded-full font-medium">Best</span>}
          <ModeIcon mode={option.mode} />
          <span className="text-sm font-semibold text-gray-800">
            {option.routeName}
          </span>
        </div>
        <span className="text-lg font-bold text-gray-900">{option.travelMinutes} min</span>
      </div>

      <div className="flex items-center gap-4 text-xs text-gray-500">
        <span>{option.transfers === 0 ? 'Direct' : `${option.transfers} transfer`}</span>
        {option.liveDelayMinutes > 0 && (
          <span className="text-amber-600">+{option.liveDelayMinutes} min delay</span>
        )}
        {option.disrupted && (
          <span className="text-red-600 font-medium">⚠ Disrupted</span>
        )}
      </div>

      <div className="mt-2 text-xs text-gray-600">
        <span className="text-green-600">●</span> {option.originStop}
        {option.transferStop && (
          <> → <span className="text-blue-600">◆</span> {option.transferStop}</>
        )}
        {' → '}<span className="text-red-600">●</span> {option.destStop}
      </div>
    </div>
  );
}

function ModeIcon({ mode }: { mode: string }) {
  if (mode.includes('→')) {
    // Transfer: show both modes
    const parts = mode.split('→').map(m => m.trim());
    return (
      <span className="flex items-center gap-0.5 text-xs">
        <ModeBadge mode={parts[0]} />
        <span className="text-gray-400">→</span>
        <ModeBadge mode={parts[1]} />
      </span>
    );
  }
  return <ModeBadge mode={mode} />;
}

function ModeBadge({ mode }: { mode: string }) {
  if (mode === 'SUBWAY') {
    return <span className="inline-flex items-center gap-0.5 bg-indigo-100 text-indigo-700 px-1.5 py-0.5 rounded text-xs font-medium">🚇 Subway</span>;
  }
  if (mode === 'BUS') {
    return <span className="inline-flex items-center gap-0.5 bg-green-100 text-green-700 px-1.5 py-0.5 rounded text-xs font-medium">🚌 Bus</span>;
  }
  return <span className="inline-flex items-center gap-0.5 bg-gray-100 text-gray-700 px-1.5 py-0.5 rounded text-xs font-medium">🚍 Transit</span>;
}

function RouteMapView({ option }: { option: RouteOption }) {
  const points: [number, number][] = [];
  if (option.originLat && option.originLon) points.push([option.originLat, option.originLon]);
  if (option.transferLat && option.transferLon) points.push([option.transferLat, option.transferLon]);
  if (option.destLat && option.destLon) points.push([option.destLat, option.destLon]);

  if (points.length < 2) return null;

  const center: [number, number] = [
    points.reduce((s, p) => s + p[0], 0) / points.length,
    points.reduce((s, p) => s + p[1], 0) / points.length,
  ];

  const originIcon = L.divIcon({
    className: '',
    html: '<div class="flex items-center justify-center w-8 h-8 rounded-full bg-green-500 border-2 border-white shadow-lg text-white text-sm font-bold">A</div>',
    iconSize: [32, 32], iconAnchor: [16, 16],
  });

  const destIcon = L.divIcon({
    className: '',
    html: '<div class="flex items-center justify-center w-8 h-8 rounded-full bg-red-500 border-2 border-white shadow-lg text-white text-sm font-bold">B</div>',
    iconSize: [32, 32], iconAnchor: [16, 16],
  });

  const transferIcon = L.divIcon({
    className: '',
    html: '<div class="flex items-center justify-center w-7 h-7 rounded-full bg-blue-500 border-2 border-white shadow-lg text-white text-xs font-bold">T</div>',
    iconSize: [28, 28], iconAnchor: [14, 14],
  });

  return (
    <div className="bg-white rounded-2xl border border-gray-100 overflow-hidden shadow-sm">
      <div className="px-4 py-2 bg-gray-50 border-b border-gray-100 flex items-center gap-2 text-xs text-gray-600">
        <span className="w-3 h-3 rounded-full bg-green-500 inline-block" /> Origin
        {option.transferStop && <><span className="w-3 h-3 rounded-full bg-blue-500 inline-block ml-3" /> Transfer</>}
        <span className="w-3 h-3 rounded-full bg-red-500 inline-block ml-3" /> Destination
      </div>
      <div className="h-[300px]">
        <MapContainer center={center} zoom={13} className="h-full w-full" style={{ minHeight: '300px' }}>
          <TileLayer
            attribution='&copy; <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>'
            url="https://{s}.tile.openstreetmap.org/{z}/{x}/{y}.png"
          />

          {/* Route line */}
          <Polyline positions={points} pathOptions={{ color: '#4f46e5', weight: 4, dashArray: '8 8' }} />

          {/* Origin marker */}
          <Marker position={[option.originLat, option.originLon]} icon={originIcon}>
            <Popup><strong>Origin:</strong> {option.originStop}</Popup>
          </Marker>

          {/* Transfer marker */}
          {option.transferLat !== 0 && option.transferLon !== 0 && (
            <Marker position={[option.transferLat, option.transferLon]} icon={transferIcon}>
              <Popup><strong>Transfer:</strong> {option.transferStop}</Popup>
            </Marker>
          )}

          {/* Destination marker */}
          <Marker position={[option.destLat, option.destLon]} icon={destIcon}>
            <Popup><strong>Destination:</strong> {option.destStop}</Popup>
          </Marker>
        </MapContainer>
      </div>
    </div>
  );
}
