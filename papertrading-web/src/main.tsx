import React from 'react';
import ReactDOM from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import App from './App';
import { MarketCatalogProvider } from './features/market/MarketCatalogContext';
import './styles.css';
import './features/market/exchange.css';

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <BrowserRouter>
      <MarketCatalogProvider><App /></MarketCatalogProvider>
    </BrowserRouter>
  </React.StrictMode>,
);
