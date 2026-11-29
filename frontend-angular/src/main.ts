import 'zone.js';
import { bootstrapApplication } from '@angular/platform-browser';
import { provideHttpClient } from '@angular/common/http';
import { provideRouter } from '@angular/router';
import { ShellComponent } from './app/layout/shell.component';
import { routes } from './app/app.routes';

bootstrapApplication(ShellComponent, { providers: [provideHttpClient(), provideRouter(routes)] })
  .catch(console.error);
